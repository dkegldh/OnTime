#!/usr/bin/env bash
# 벌금 조회 API 부하 테스트: #86 인덱스·쿼리 변경 전후 비교 (#88). 결과 정리는 docs/perf/fine-ledger-load-test.md.
#
# 1. 버리는 PostgreSQL 18(CPU 2, 메모리 2GB), Redis 컨테이너를 127.0.0.1 의 별도 포트로 띄운다. 로컬 DB(docker compose)는
#    건드리지 않는다.
# 2. 변경 전 커밋(BEFORE_REF, 기본 #86 머지 직전 develop)을 git worktree 로 빌드해 띄운다. Flyway 가 V1·V2 를 적용하면
#    시드(perf/fine-ledger/seed.sql, 원장 53만 행)를 넣고 측정한다.
# 3. 지금 작업 트리를 빌드해 같은 DB 에 띄운다. Flyway 가 V3(인덱스)를 적용하면 같은 측정을 한다.
# 측정: RATES 의 초당 반복 수마다 고정 부하로 DURATION 동안 잰다(반복 1번 = 요청 약 4번). 각 측정 전에 60초 워밍업.
# p95 가 1초를 넘거나 k6 가 버린 반복이 1%를 넘으면(앱이 따라오지 못함) 그 버전은 더 높은 단계를 건너뛴다.
# 측정 구간 동안 DB 컨테이너 CPU 사용률(docker stats, 한도 200% = CPU 2개)도 기록한다.
#
# JWT 서명 키는 실행마다 새로 만들고 저장하지 않는다. 결과(k6 요약 JSON, 앱 로그)는 OUT 디렉터리에 남는다.
#
# 사용법 (저장소 루트에서, Docker·k6·jq 필요):
#   perf/k6/run.sh
#   RATES="25 50" DURATION=20s perf/k6/run.sh
set -euo pipefail

cd "$(dirname "$0")/../.."
ROOT=$(pwd)
BEFORE_REF=${BEFORE_REF:-5098581}
RATES=${RATES:-"10 25 50 100 200 400"}
DURATION=${DURATION:-30s}
OUT=${OUT:-$(mktemp -d "${TMPDIR:-/tmp}/ontime-k6.XXXXXX")}
PG=ontime-k6-pg
REDIS=ontime-k6-redis
PG_PORT=55432
REDIS_PORT=56379
APP_PORT=18080
WORKTREE="$OUT/before-src"
APP_PID=

JWT_SECRET=$(openssl rand -hex 32)

cleanup() {
  [ -n "$APP_PID" ] && kill "$APP_PID" 2>/dev/null && wait "$APP_PID" 2>/dev/null || true
  docker rm -f "$PG" "$REDIS" >/dev/null 2>&1 || true
  git -C "$ROOT" worktree remove --force "$WORKTREE" >/dev/null 2>&1 || true
}
trap cleanup EXIT

psql_() { docker exec -i "$PG" psql -q -U ontime -d ontime -v ON_ERROR_STOP=1 "$@"; }

wait_for() {  # $1 설명, 나머지: 성공할 때까지 돌릴 명령
  local what=$1; shift
  for i in $(seq 120); do
    "$@" >/dev/null 2>&1 && return 0
    [ "$i" = 120 ] && { echo "$what 이(가) 120초 안에 준비되지 않았습니다" >&2; return 1; }
    sleep 1
  done
}

start_app() {  # $1 jar, $2 이름
  # 비밀값이 아니라 기동에만 필요한 더미 OAuth 값이다. SQL 로그는 꺼서 측정에 섞이지 않게 한다.
  GOOGLE_CLIENT_ID=k6-dummy GOOGLE_CLIENT_SECRET=k6-dummy KAKAO_CLIENT_ID=k6-dummy KAKAO_CLIENT_SECRET=k6-dummy \
  JWT_SECRET_KEY="$JWT_SECRET" \
  java -Xms1g -Xmx1g -jar "$1" \
    --server.port=$APP_PORT \
    --spring.datasource.url="jdbc:postgresql://127.0.0.1:$PG_PORT/ontime" \
    --spring.datasource.username=ontime --spring.datasource.password=unused \
    --spring.data.redis.host=127.0.0.1 --spring.data.redis.port=$REDIS_PORT \
    --spring.jpa.show-sql=false --spring.jpa.properties.hibernate.format_sql=false \
    --ontime.scheduler.enabled=false \
    > "$OUT/app-$2.log" 2>&1 &
  APP_PID=$!
  wait_for "앱($2)" curl -sf "http://127.0.0.1:$APP_PORT/api/v1/health"
}

stop_app() {
  kill "$APP_PID"; wait "$APP_PID" 2>/dev/null || true; APP_PID=
}

k6_() {  # $1 이름, 나머지: k6 환경 변수
  local name=$1 sampler; shift
  # DB CPU 를 2초 간격으로 기록한다. 워밍업(60초)이 끝난 뒤의 표본만 쓴다.
  (
    start=$(date +%s)
    while true; do
      cpu=$(docker stats --no-stream --format '{{.CPUPerc}}' "$PG" | tr -d '%')
      echo "$(( $(date +%s) - start )) $cpu"
      sleep 2
    done
  ) > "$OUT/$name.dbcpu" 2>/dev/null &
  sampler=$!
  env "$@" BASE_URL="http://127.0.0.1:$APP_PORT" JWT_SECRET="$JWT_SECRET" SUMMARY_OUT="$OUT/$name.json" \
    k6 run --quiet --no-color perf/k6/fine-ledger.js > "$OUT/$name.log" 2>&1
  kill "$sampler" 2>/dev/null; wait "$sampler" 2>/dev/null || true
  report "$name"
  awk '$1 >= 62 && $2 != "" { n++; s += $2; if ($2 > m) m = $2 }
       END { if (n) printf "    DB CPU        평균 %.0f%% / 최대 %.0f%% (한도 200%%, 표본 %d개)\n", s / n, m, n }' \
    "$OUT/$name.dbcpu"
}

report() {  # k6 요약 JSON 에서 측정 구간만 뽑아 한 줄씩 출력
  jq -r --arg name "$1" '
    def ms(m): if m == null then "-" else (m.values | "p50 \(.med|.*100|round/100) / p95 \(."p(95)"|.*100|round/100) / p99 \(."p(99)"|.*100|round/100) ms") end;
    .metrics as $m
    | "  [\($name)] 요청 \($m["http_reqs{phase:measure}"].values.count), 실패율 \($m["http_req_failed{phase:measure}"].values.rate), 버린 반복 \($m.dropped_iterations.values.count // 0)",
      "    전체           \(ms($m["http_req_duration{phase:measure}"]))",
      ( ["summary","ledger_first","ledger_cursor","ledger_user"][] as $n
        | "    \($n | . + "               " | .[0:15]) \(ms($m["http_req_duration{phase:measure,name:\($n)}"]))" )
  ' "$OUT/$1.json"
}

measure() {  # $1 버전 이름
  local name
  for rate in $RATES; do
    name="$1-rate-$rate"
    k6_ "$name" RATE="$rate" DURATION="$DURATION"
    # 버린 반복 비율 = 버린 반복 / (측정 구간 목표 반복 수 = RATE × 측정 초)
    if jq -e --argjson target "$(( rate * ${DURATION%s} ))" '
          (.metrics["http_req_duration{phase:measure}"].values."p(95)" > 1000)
          or (((.metrics.dropped_iterations.values.count // 0) / $target) > 0.01)' "$OUT/$name.json" >/dev/null; then
      echo "  → 초당 $rate 회에서 한계를 넘어 더 높은 단계는 건너뜁니다"
      break
    fi
  done
}

echo "결과 디렉터리: $OUT"

echo "## 빌드"
git -C "$ROOT" worktree add --detach "$WORKTREE" "$BEFORE_REF" >/dev/null
(cd "$WORKTREE" && ./gradlew -q bootJar -x test) 
./gradlew -q bootJar -x test
BEFORE_JAR=$(ls "$WORKTREE"/build/libs/*.jar | grep -v plain | head -1)
AFTER_JAR=$(ls build/libs/*.jar | grep -v plain | head -1)

echo "## 컨테이너"
docker rm -f "$PG" "$REDIS" >/dev/null 2>&1 || true
docker run -d --name "$PG" --cpus=2 --memory=2g -p "127.0.0.1:$PG_PORT:5432" \
  -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=ontime -e POSTGRES_DB=ontime postgres:18 >/dev/null
docker run -d --name "$REDIS" -p "127.0.0.1:$REDIS_PORT:6379" redis:7.4 >/dev/null
wait_for PostgreSQL docker exec "$PG" pg_isready -U ontime -d ontime -h 127.0.0.1

echo "## 변경 전 ($BEFORE_REF): Flyway V1·V2 → 시드"
start_app "$BEFORE_JAR" before
psql_ < perf/fine-ledger/seed.sql | grep -E '^ *(CHARGE|PAYMENT|WAIVE) ' || true
psql_ -c 'vacuum analyze;'
measure before
stop_app

echo "## 변경 후 (작업 트리): Flyway V3"
start_app "$AFTER_JAR" after
psql_ -c 'analyze fine_ledger;'
psql_ -At -c "select version || ' ' || description from flyway_schema_history order by installed_rank;"
measure after
stop_app

echo "결과 디렉터리: $OUT"
