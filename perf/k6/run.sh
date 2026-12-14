#!/usr/bin/env bash
# Fine query API load test: compares before and after the #86 index/query change (#88). Results are written up in docs/perf/fine-ledger-load-test.md.
#
# Steps
#   1. Start throwaway PostgreSQL 18 (2 CPUs, 2GB memory) and Redis 7.4 containers on separate ports on 127.0.0.1.
#      The local DB (docker compose) is not touched.
#   2. Build the before commit (BEFORE_REF, default: develop just before #86 was merged) from a git worktree and start it.
#      Once Flyway has applied V1 and V2, load the seed (perf/fine-ledger/seed.sql, 530k ledger rows) and run vacuum analyze.
#   3. Measure the before version, then the current working tree, against the same DB. The after version gets V3 (indexes) applied by Flyway.
#      Restart PostgreSQL before each version so both start with an empty shared_buffers. (The OS page cache inside
#      the Docker VM is not cleared.)
#   4. For each per-second iteration count in RATES, run REPEATS times. Each run starts a fresh app (so JIT state and step order
#      don't carry over), warms up for 30 seconds, then measures for DURATION. One iteration is about 4 requests.
#      The first time the median p95 of a step exceeds 1 second, or the median share of iterations that did not finish exceeds 1%
#      (dropped by k6 + cut off unfinished at the end of the window), that version skips the higher steps.
#   5. Over each measurement window, record DB container CPU (cgroup usage_usec, nr_throttled), app and k6 process CPU,
#      and the number of active DB connections, sampled about once per second.
#
# The JWT signing key is regenerated on every run and is never saved. Results (per-run k6 JSON, samples, app logs, results.tsv) stay in OUT.
#
# Process CPU is read in macOS `ps -o time=` format ([min:]sec.xx). On Linux, use /proc/<pid>/stat instead.
#
# Usage (from the repository root, on macOS; needs Docker, k6, jq, perl):
#   perf/k6/run.sh
#   RATES="25 50" REPEATS=1 DURATION=20s perf/k6/run.sh
set -euo pipefail

cd "$(dirname "$0")/../.."
ROOT=$(pwd)
BEFORE_REF=${BEFORE_REF:-5098581}
RATES=${RATES:-"10 25 30 35 40 50 100 200 400 800"}
REPEATS=${REPEATS:-3}
DURATION=${DURATION:-30s}
VUS=${VUS:-300}
OUT=${OUT:-$(mktemp -d "${TMPDIR:-/tmp}/ontime-k6.XXXXXX")}
PG=ontime-k6-pg
REDIS=ontime-k6-redis
PG_PORT=55432
REDIS_PORT=56379
APP_PORT=18080
WORKTREE="$OUT/before-src"
APP_PID=
SAMPLER_PID=
K6_PID=

[[ "$DURATION" =~ ^[0-9]+s$ ]] || { echo "DURATION 은 초 단위(예: 30s)여야 합니다: $DURATION" >&2; exit 2; }
DURATION_S=${DURATION%s}
mkdir -p "$OUT"
JWT_SECRET=$(openssl rand -hex 32)

cleanup() {
  [ -n "$SAMPLER_PID" ] && kill "$SAMPLER_PID" 2>/dev/null || true
  [ -n "$K6_PID" ] && kill "$K6_PID" 2>/dev/null || true
  [ -n "$APP_PID" ] && kill "$APP_PID" 2>/dev/null && wait "$APP_PID" 2>/dev/null || true
  docker rm -f "$PG" "$REDIS" >/dev/null 2>&1 || true
  git -C "$ROOT" worktree remove --force "$WORKTREE" >/dev/null 2>&1 || true
}
trap cleanup EXIT
trap 'exit 130' INT TERM

now_ms() { perl -MTime::HiRes=time -e 'printf "%d\n", time * 1000'; }
psql_() { docker exec -i "$PG" psql -q -U ontime -d ontime -v ON_ERROR_STOP=1 "$@"; }

wait_for() {  # $1 설명, 나머지: 성공할 때까지 돌릴 명령
  local what=$1; shift
  for i in $(seq 120); do
    "$@" >/dev/null 2>&1 && return 0
    [ "$i" = 120 ] && { echo "$what 이(가) 120초 안에 준비되지 않았습니다" >&2; return 1; }
    sleep 1
  done
}


start_app() {  # $1 jar, $2 로그 이름
  if curl -s -o /dev/null "http://127.0.0.1:$APP_PORT/"; then
    echo "포트 $APP_PORT 을 이미 다른 프로세스가 쓰고 있습니다" >&2; exit 1
  fi
  # 비밀값이 아니라 기동에만 필요한 더미 OAuth 값이다. SQL 로그와 스케줄러는 꺼서 측정에 섞이지 않게 한다.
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
  for i in $(seq 120); do
    # 시작 전에 포트가 비어 있었으므로, 여기서 응답하는 것은 이번에 띄운 앱이다
    curl -sf "http://127.0.0.1:$APP_PORT/api/v1/health" >/dev/null 2>&1 && return 0
    kill -0 "$APP_PID" 2>/dev/null || { echo "앱($2)이 뜨지 못했습니다: $OUT/app-$2.log" >&2; exit 1; }
    sleep 1
  done
  echo "앱($2)이 120초 안에 준비되지 않았습니다" >&2; exit 1
}

stop_app() {
  kill "$APP_PID"; wait "$APP_PID" 2>/dev/null || true; APP_PID=
}

restart_pg() {
  docker restart "$PG" >/dev/null
  wait_for PostgreSQL docker exec "$PG" pg_isready -U ontime -d ontime -h 127.0.0.1
}

cpu_seconds() {  # ps 의 누적 CPU 시간([[시:]분:]초.xx) → 초. 프로세스가 없으면 빈 값
  ps -o time= -p "$1" 2>/dev/null | awk -F: '{ s = 0; for (i = 1; i <= NF; i++) s = s * 60 + $i; print s }'
}

# 약 1초 간격 표본: 시각(ms) DB_usage_usec DB_nr_throttled 앱_CPU초 k6_CPU초 DB_active연결
sample_loop() {  # $1 k6 PID
  while docker inspect "$PG" >/dev/null 2>&1 && kill -0 "$1" 2>/dev/null; do
    local t stat active
    t=$(now_ms)
    stat=$(docker exec "$PG" cat /sys/fs/cgroup/cpu.stat | awk '$1 == "usage_usec" { u = $2 } $1 == "nr_throttled" { t = $2 } END { print u, t }')
    active=$(psql_ -At -c "select count(*) from pg_stat_activity where state = 'active' and backend_type = 'client backend' and pid <> pg_backend_pid();" 2>/dev/null || echo "")
    echo "$t $stat $(cpu_seconds "$APP_PID") $(cpu_seconds "$1") $active"
    sleep 1
  done
}

run_once() {  # $1 버전, $2 rate, $3 회차
  local name="$1-rate-$2-run-$3"
  env BASE_URL="http://127.0.0.1:$APP_PORT" JWT_SECRET="$JWT_SECRET" RATE="$2" DURATION="$DURATION" VUS="$VUS" \
    SUMMARY_OUT="$OUT/$name.json" k6 run --quiet --no-color perf/k6/fine-ledger.js > "$OUT/$name.log" 2>&1 &
  K6_PID=$!
  sample_loop "$K6_PID" > "$OUT/$name.samples" 2>/dev/null &
  SAMPLER_PID=$!
  wait "$K6_PID" || { echo "k6 실패: $OUT/$name.log" >&2; exit 1; }
  K6_PID=
  kill "$SAMPLER_PID" 2>/dev/null || true; wait "$SAMPLER_PID" 2>/dev/null || true; SAMPLER_PID=
  record "$1" "$2" "$3" "$name"
}

# 한 번의 실행을 results.tsv 한 줄로 남긴다. CPU 는 측정 구간 [t0 + 워밍업, + DURATION] 안의 첫 표본과 마지막 표본의 차이로 계산한다.
record() {  # $1 버전, $2 rate, $3 회차, $4 이름
  local json="$OUT/$4.json" ws we cpu
  ws=$(jq '.setup_data.t0 + .setup_data.warmupMs' "$json")
  we=$(( ws + DURATION_S * 1000 ))
  cpu=$(awk -v ws="$ws" -v we="$we" '
    NF >= 6 && $1 >= ws && $1 <= we {
      if (n && $1 - t1 > 3000) gap = 1  # 표본 간격이 3초를 넘음(노트북 잠들기 등). 평균이 낮게 나오므로 버린다
      if (!n) { t0 = $1; u0 = $2; th0 = $3; a0 = $4; k0 = $5 }
      t1 = $1; u1 = $2; th1 = $3; a1 = $4; k1 = $5; act += $6; n++
    }
    END {
      if (n < 2 || gap) { print "- - - - -"; exit }
      sec = (t1 - t0) / 1000
      printf "%.2f %d %.2f %.2f %.1f\n", (u1 - u0) / 1e6 / sec, th1 - th0, (a1 - a0) / sec, (k1 - k0) / sec, act / n
    }' "$OUT/$4.samples")
  jq -r --arg v "$1" --argjson rate "$2" --argjson run "$3" --argjson dur "$DURATION_S" --arg cpu "$cpu" '
    .metrics as $m
    | def p(k; s): ($m[k].values[s] // null) | if . == null then "-" else (. * 100 | round / 100 | tostring) end;
      ($cpu | split(" ")) as $c
    | [ $v, $rate, $run,
        (($m["http_reqs{phase:measure}"].values.count // 0) / $dur * 10 | round / 10),
        p("http_req_duration{phase:measure}"; "med"),
        p("http_req_duration{phase:measure}"; "p(95)"),
        p("http_req_duration{phase:measure}"; "p(99)"),
        (($m["dropped_iterations{scenario:measure}"].values.count // 0) / ($rate * $dur) * 1000 | round / 10),
        ($m["http_req_failed{phase:measure}"].values.rate // 0),
        ($m["checks{phase:measure}"].values.rate // 0),
        ($m["cursor_skipped{phase:measure}"].values.count // 0),
        $c[0], $c[1], $c[2], $c[3], $c[4],
        p("http_req_duration{phase:measure,name:summary}"; "p(95)"),
        p("http_req_duration{phase:measure,name:ledger_first}"; "p(95)"),
        p("http_req_duration{phase:measure,name:ledger_cursor}"; "p(95)"),
        p("http_req_duration{phase:measure,name:ledger_user}"; "p(95)"),
        # 끝나지 못한 반복(측정 끝에 끊김)과, 버린 반복까지 더한 비율(%)
        (($rate * $dur - ($m["dropped_iterations{scenario:measure}"].values.count // 0)
          - ($m["iterations_done{phase:measure}"].values.count // 0)) / ($rate * $dur) * 1000 | round / 10),
        (($rate * $dur - ($m["iterations_done{phase:measure}"].values.count // 0)) / ($rate * $dur) * 1000 | round / 10) ]
    | @tsv' "$json" | tee -a "$OUT/results.tsv" | awk -F'\t' '{
      printf "  %s %s회/초 #%s  처리 %s 요청/초, p50 %s / p95 %s / p99 %s ms, 버린 반복 %s%%, 끝나지 못한 반복 %s%%, 실패 %s, check %s, DB %s코어(스로틀 %s) 앱 %s코어 k6 %s코어, DB 활성 연결 %s\n",
        $1, $2, $3, $4, $5, $6, $7, $8, $21, $9, $10, $12, $13, $14, $15, $16 }'
}

# results.tsv 에서 버전·rate 의 열 $3 중앙값.
# "-" 는 값이 없다는 뜻이다. 지연 열(5~7, 17~20)에서는 측정 구간에 완료된 요청이 없다는 뜻이라 가장 나쁜 값(무한대)으로 친다.
# 그 밖의 열(CPU 등)에서는 표본이 모자랐다는 뜻이라, 하나라도 있으면 "-" 를 낸다.
median_of() {
  awk -F'\t' -v v="$1" -v r="$2" -v c="$3" '
    $1 == v && $2 == r { x = $c; if (x == "-") { if (c >= 5 && c <= 7 || c >= 17 && c <= 20) x = 1e18; else bad = 1 } a[n++] = x + 0 }
    END {
      if (bad || !n) { print "-"; exit }
      for (i = 0; i < n; i++) for (j = i + 1; j < n; j++) if (a[j] < a[i]) { t = a[i]; a[i] = a[j]; a[j] = t }
      m = a[int((n - 1) / 2)]; if (m >= 1e18) print "-"; else print m
    }' "$OUT/results.tsv"
}

measure() {  # $1 버전, $2 jar
  for rate in $RATES; do
    for run in $(seq "$REPEATS"); do
      start_app "$2" "$1-$rate-$run"
      run_once "$1" "$rate" "$run"
      stop_app
    done
    local p95 notdone
    p95=$(median_of "$1" "$rate" 6); notdone=$(median_of "$1" "$rate" 22)
    if awk -v p="$p95" -v d="$notdone" 'BEGIN { exit !(p == "-" || (p + 0) > 1000 || (d + 0) > 1) }'; then
      echo "  → $1: 초당 $rate 회에서 한계를 넘어(p95 중앙값 ${p95}ms, 마치지 못한 반복 ${notdone}%) 더 높은 단계는 건너뜁니다"
      break
    fi
  done
}

echo "결과 디렉터리: $OUT"
printf 'version\trate\trun\treq_per_s\tp50\tp95\tp99\tdropped_pct\tfail_rate\tcheck_rate\tcursor_skipped\tdb_cores\tdb_throttled\tapp_cores\tk6_cores\tdb_active\tp95_summary\tp95_ledger_first\tp95_ledger_cursor\tp95_ledger_user\tunfinished_pct\tnot_done_pct\n' > "$OUT/results.tsv"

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

echo "## 시드 (변경 전 앱으로 Flyway V1·V2 적용 뒤)"
start_app "$BEFORE_JAR" before-migrate
psql_ < perf/fine-ledger/seed.sql > "$OUT/seed.log" 2>&1
stop_app
[ "$(psql_ -At -c 'select count(*) from fine_ledger')" -gt 500000 ] || { echo "시드가 기대만큼 들어가지 않았습니다: $OUT/seed.log" >&2; exit 1; }
psql_ -c 'vacuum analyze;'

echo "## 변경 전 ($BEFORE_REF)"
restart_pg
measure before "$BEFORE_JAR"

echo "## 변경 후 (작업 트리): Flyway V3 적용"
restart_pg
start_app "$AFTER_JAR" after-migrate
stop_app
psql_ -c 'analyze fine_ledger;'
psql_ -At -c "select version || ' ' || description from flyway_schema_history order by installed_rank;"
restart_pg
measure after "$AFTER_JAR"

echo "## 단계별 중앙값 (회차 ${REPEATS}번, 열마다 따로 낸 중앙값)"
awk -F'\t' 'NR > 1 { k = $1 "\t" $2; if (!(k in seen)) { seen[k] = 1; keys[n++] = k } }
  END { for (i = 0; i < n; i++) print keys[i] }' "$OUT/results.tsv" | while IFS=$'\t' read -r v r; do
  printf '  %-6s %4s회/초  처리 %s 요청/초  p50 %s  p95 %s (범위 %s)  p99 %s ms  버린 반복 %s%%  끝나지 못한 반복 %s%%  DB %s코어  앱 %s코어  k6 %s코어  DB 활성 %s\n' \
    "$v" "$r" "$(median_of "$v" "$r" 4)" "$(median_of "$v" "$r" 5)" "$(median_of "$v" "$r" 6)" \
    "$(awk -F'\t' -v v="$v" -v r="$r" '$1 == v && $2 == r { if ($6 == "-") { none = 1; next } if (min == "" || $6 + 0 < min) min = $6 + 0; if ($6 + 0 > max) max = $6 + 0 }
      END { print (min == "" ? "-" : min) "~" (none ? "-" : max) }' "$OUT/results.tsv")" \
    "$(median_of "$v" "$r" 7)" "$(median_of "$v" "$r" 8)" "$(median_of "$v" "$r" 21)" "$(median_of "$v" "$r" 12)" \
    "$(median_of "$v" "$r" 14)" "$(median_of "$v" "$r" 15)" "$(median_of "$v" "$r" 16)"
done
echo "결과 디렉터리: $OUT"
