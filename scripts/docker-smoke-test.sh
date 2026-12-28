#!/usr/bin/env bash
# Docker 이미지 실행 확인 (#103).
# 이미지를 PostgreSQL·Redis 컨테이너와 함께 운영(prod) 프로필로 띄워, 운영 설정이 실제로 적용됐는지 본다.
#
# 1. 정상 실행: 필수 환경 변수를 모두 주고 띄운다.
#    - 헬스 체크 {"status":"ok"}, prod 프로필, root 아닌 사용자
#    - Flyway: 저장소의 마이그레이션 파일이 모두 적용됐고 실패 기록이 없음
#    - Redis: 애플리케이션이 이 Redis 에서 회차 이벤트 채널을 구독함 (헬스 체크는 Redis 를 보지 않으므로 따로 확인)
#    - 스케줄러: 짧은 주기로 한 번 돌아 ShedLock 잠금 행을 남김
#    - CORS: FRONTEND_URL 출처만 허용
#    - 소셜 로그인: 구글·카카오 인가 요청이 각 제공자로 리다이렉트
#    - 로그에 ERROR 가 없음
# 2. 필수 값 누락: yaml 에서 뽑은 필수 환경 변수를 하나씩 빼고 띄워, 진입점이 그 값 때문에 막는지 본다.
#    (운영 설정에 기본값이 붙어 조용히 다른 값으로 뜨거나, Spring 이 빈 값을 글자 그대로 넣고 뜨는 것을 막는다)
#
# 사용: scripts/docker-smoke-test.sh [이미지]   (기본: ontime-backend:local)
# 모든 값은 이 확인에만 쓰는 더미 값이다. 실제 비밀값이 아니다.
set -euo pipefail

IMAGE="${1:-ontime-backend:local}"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PREFIX="ontime-smoke-$$"
NETWORK="$PREFIX"
DB="$PREFIX-db"
REDIS="$PREFIX-redis"
APP="$PREFIX-app"
STARTUP_TIMEOUT_SECONDS=120
FRONTEND_URL="https://app.example.com"

cleanup() {
  local status=$?
  if [ "$status" -ne 0 ] && docker container inspect "$APP" > /dev/null 2>&1; then
    echo "---- 애플리케이션 로그 ----"
    docker logs "$APP" 2>&1 | tail -n 200 || true
  fi
  docker rm -f "$APP" "$DB" "$REDIS" > /dev/null 2>&1 || true
  docker network rm "$NETWORK" > /dev/null 2>&1 || true
  exit "$status"
}
trap cleanup EXIT

fail() {
  echo "실패: $*" >&2
  exit 1
}

# 필수 환경 변수: 운영에서 읽는 설정(application.yaml, application-prod.yaml)에서 기본값 없이 쓰는 ${VAR}.
# 손으로 적은 목록이 아니라 yaml 에서 뽑으므로, yaml 에 새 필수 값을 넣고 진입점 확인을 빠뜨리면 아래 2번에서 실패한다.
REQUIRED_ENV=()
while IFS= read -r name; do
  REQUIRED_ENV+=("$name")
# 주석 줄은 뺀다. (주석 속 예시가 필수 값으로 잡히지 않게)
done < <(grep -hv '^[[:space:]]*#' \
  "$ROOT_DIR/src/main/resources/application.yaml" "$ROOT_DIR/src/main/resources/application-prod.yaml" \
  | grep -oE '\$\{[A-Z][A-Z0-9_]*\}' \
  | sed -E 's/^\$\{(.*)\}$/\1/' | sort -u)
[ "${#REQUIRED_ENV[@]}" -gt 0 ] || fail "yaml 에서 필수 환경 변수를 찾지 못했습니다"

# 진입점(docker/entrypoint.sh)이 확인하는 목록과 같아야 한다. 다르면 어느 쪽을 고칠지 알려 준다.
ENTRYPOINT_ENV="$(sed -n 's/^REQUIRED_ENV="\(.*\)"$/\1/p' "$ROOT_DIR/docker/entrypoint.sh" \
  | tr ' ' '\n' | sed '/^$/d' | sort -u)"
YAML_ENV="$(printf '%s\n' "${REQUIRED_ENV[@]}")"
[ "$ENTRYPOINT_ENV" = "$YAML_ENV" ] || fail "yaml 의 필수 환경 변수와 docker/entrypoint.sh 의 REQUIRED_ENV 가 다릅니다
  yaml: $(echo $YAML_ENV)
  entrypoint: $(echo $ENTRYPOINT_ENV)"

# 조건 명령이 성공할 때까지 1초 간격으로 최대 $1 초 기다린다.
wait_until() {
  local seconds="$1"
  shift
  for _ in $(seq 1 "$seconds"); do
    if "$@" > /dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

psql_value() {
  docker exec "$DB" psql -U ontime -d ontime -tAc "$1"
}

# 서명 키는 실행마다 랜덤으로 만든다 (UTF-8 32바이트 이상이어야 함)
JWT_SECRET_KEY="$(head -c 48 /dev/urandom | base64 | tr -d '\n')"

env_value() {
  case "$1" in
    DB_URL) echo "jdbc:postgresql://$DB:5432/ontime" ;;
    DB_USERNAME) echo "ontime" ;;
    DB_PASSWORD) echo "smoke-test-only" ;;
    REDIS_HOST) echo "$REDIS" ;;
    FRONTEND_URL) echo "$FRONTEND_URL" ;;
    JWT_SECRET_KEY) echo "$JWT_SECRET_KEY" ;;
    *) echo "smoke-dummy" ;;
  esac
}

# 애플리케이션 컨테이너를 띄운다. 인자로 준 이름의 필수 환경 변수는 뺀다.
# SPRING_PROFILES_ACTIVE 는 주지 않는다. 이미지 기본값(prod)으로 뜨는지 확인한다.
start_app() {
  local omit="${1:-}"
  local args=() name
  for name in "${REQUIRED_ENV[@]}"; do
    if [ "$name" != "$omit" ]; then
      args+=(-e "$name=$(env_value "$name")")
    fi
  done
  docker rm -f "$APP" > /dev/null 2>&1 || true
  # 스케줄러 주기는 덮어쓰지 않는다. 운영 설정(기본 매분 0초)으로 실제로 도는지 확인한다.
  docker run -d --name "$APP" --network "$NETWORK" -p 127.0.0.1::8080 \
    "${args[@]}" "$IMAGE" > /dev/null
}

docker network create "$NETWORK" > /dev/null
docker run -d --name "$DB" --network "$NETWORK" \
  -e POSTGRES_DB=ontime -e POSTGRES_USER=ontime -e POSTGRES_PASSWORD=smoke-test-only \
  -e TZ=UTC \
  postgres:18 > /dev/null
docker run -d --name "$REDIS" --network "$NETWORK" redis:7.4 > /dev/null

# TCP 로 확인한다. 초기화 중의 임시 서버는 unix 소켓만 열어, 소켓으로 확인하면 재시작 전에 준비됐다고 나온다.
echo "PostgreSQL 준비를 기다리는 중..."
wait_until 60 docker exec "$DB" pg_isready -h 127.0.0.1 -U ontime -d ontime \
  || fail "PostgreSQL 이 뜨지 않았습니다"

# ---- 1. 정상 실행 ----
start_app
PORT="$(docker port "$APP" 8080/tcp 2> /dev/null | head -n 1 | awk -F: '{print $NF}')" || true
[ -n "$PORT" ] || fail "애플리케이션 컨테이너가 바로 종료됐습니다"
BASE="http://127.0.0.1:$PORT"

echo "애플리케이션 시작을 기다리는 중... ($BASE/api/v1/health)"
BODY=""
for _ in $(seq 1 "$STARTUP_TIMEOUT_SECONDS"); do
  if [ "$(docker inspect -f '{{.State.Running}}' "$APP")" != "true" ]; then
    fail "애플리케이션 컨테이너가 종료됐습니다"
  fi
  if BODY="$(curl -fsS "$BASE/api/v1/health" 2> /dev/null)"; then
    break
  fi
  sleep 1
done
[ -n "$BODY" ] || fail "${STARTUP_TIMEOUT_SECONDS}초 안에 헬스 체크가 응답하지 않았습니다"
[ "$BODY" = '{"status":"ok"}' ] || fail "헬스 체크 응답이 다릅니다: $BODY"

[ "$(docker exec "$APP" id -u)" != "0" ] || fail "root 사용자로 실행 중입니다"

# Flyway: 저장소의 마이그레이션 파일 수와 마지막 버전이 DB 기록과 같아야 한다
EXPECTED_MIGRATIONS="$(find "$ROOT_DIR/src/main/resources/db/migration" -name 'V*__*.sql' | wc -l | tr -d ' ')"
EXPECTED_LATEST="$(find "$ROOT_DIR/src/main/resources/db/migration" -name 'V*__*.sql' -exec basename {} \; \
  | sed -E 's/^V([0-9]+)__.*/\1/' | sort -n | tail -n 1)"
APPLIED="$(psql_value "select count(*) from flyway_schema_history where success and version is not null")"
FAILED="$(psql_value "select count(*) from flyway_schema_history where not success")"
LATEST="$(psql_value "select version from flyway_schema_history where success order by installed_rank desc limit 1")"
[ "$APPLIED" = "$EXPECTED_MIGRATIONS" ] \
  || fail "Flyway 마이그레이션 $EXPECTED_MIGRATIONS 개 중 $APPLIED 개만 적용됐습니다"
[ "$FAILED" = "0" ] || fail "실패한 Flyway 마이그레이션 기록이 있습니다"
[ "$LATEST" = "$EXPECTED_LATEST" ] || fail "마지막 마이그레이션 버전이 $LATEST 입니다 (기대: $EXPECTED_LATEST)"

# Redis: 회차 실시간 이벤트(MeetingEventRelay.CHANNEL) 구독자가 이 Redis 에 있어야 한다. 구독은 비동기라 기다린다.
redis_subscribed() {
  local count
  count="$(docker exec "$REDIS" redis-cli PUBSUB NUMSUB meeting-events | sed -n 2p)"
  [ "${count:-0}" -ge 1 ]
}
wait_until 20 redis_subscribed || fail "애플리케이션이 Redis 채널 meeting-events 를 구독하지 않았습니다"

# 스케줄러: 한 번 돌면 ShedLock 잠금 행이 생긴다 (운영 주기 설정으로 돌고, prod DB 에서 ShedLock 이 동작하는지)
# 주기를 덮어쓰지 않으므로 다음 분 0초까지 기다린다. 운영 yaml 에서 주기를 "-" 로 두거나 끄면 여기서 실패한다.
scheduler_ran() {
  [ "$(psql_value "select count(*) from shedlock")" -ge 1 ]
}
echo "스케줄러 첫 실행을 기다리는 중... (다음 분 0초, 최대 75초)"
wait_until 75 scheduler_ran || fail "스케줄러가 돌지 않았습니다 (shedlock 행 없음)"
# 잠금 행은 작업 본문보다 먼저 생긴다. 본문(지각·결석 쿼리)의 오류 로그까지 아래 ERROR 검사에 들어가도록 잠시 더 기다린다.
sleep 5

# CORS: FRONTEND_URL 출처만 허용한다
preflight_allow_origin() {
  curl -sS -o /dev/null -D - -X OPTIONS "$BASE/api/v1/health" \
    -H "Origin: $1" -H "Access-Control-Request-Method: GET" \
    | tr -d '\r' | awk 'tolower($1) == "access-control-allow-origin:" {print $2}'
}
[ "$(preflight_allow_origin "$FRONTEND_URL")" = "$FRONTEND_URL" ] \
  || fail "CORS 가 FRONTEND_URL($FRONTEND_URL) 을 허용하지 않습니다"
[ -z "$(preflight_allow_origin "http://localhost:5173")" ] \
  || fail "CORS 가 FRONTEND_URL 이 아닌 출처(http://localhost:5173)를 허용합니다"

# 소셜 로그인: 인가 요청이 각 제공자의 인가 주소로 리다이렉트되어야 한다
authorization_redirect() {
  curl -sS -o /dev/null -w '%{http_code} %{redirect_url}' "$BASE/oauth2/authorization/$1"
}
case "$(authorization_redirect google)" in
  "302 https://accounts.google.com/"*) ;;
  *) fail "구글 인가 요청이 구글로 리다이렉트되지 않습니다: $(authorization_redirect google)" ;;
esac
case "$(authorization_redirect kakao)" in
  "302 https://kauth.kakao.com/oauth/authorize"*) ;;
  *) fail "카카오 인가 요청이 카카오로 리다이렉트되지 않습니다: $(authorization_redirect kakao)" ;;
esac

# 로그를 먼저 받아 둔다. pipefail 에서 grep -q 가 먼저 끝나면 docker logs 가 SIGPIPE 로 실패해 결과가 뒤집힌다.
APP_LOGS="$(docker logs "$APP" 2>&1)"
grep -q 'profile is active: "prod"' <<< "$APP_LOGS" || fail "prod 프로필로 뜨지 않았습니다"
if grep -E '^[^ ]+ +ERROR ' <<< "$APP_LOGS"; then
  fail "애플리케이션 로그에 ERROR 가 있습니다"
fi

echo "정상 실행 성공: $BODY (prod 프로필, root 아닌 사용자, 마이그레이션 $APPLIED 개, Redis 구독, 스케줄러, CORS, 소셜 로그인)"

# ---- 2. 필수 값 누락 ----
for name in "${REQUIRED_ENV[@]}"; do
  start_app "$name"
  exited() { [ "$(docker inspect -f '{{.State.Running}}' "$APP")" = "false" ]; }
  wait_until "$STARTUP_TIMEOUT_SECONDS" exited || fail "$name 없이도 애플리케이션이 떠 있습니다"
  [ "$(docker inspect -f '{{.State.ExitCode}}' "$APP")" != "0" ] || fail "$name 없이 종료 코드 0 으로 끝났습니다"
  # 진입점이 java 를 띄우기 전에 막아야 한다. (Spring 은 일부 값이 빠져도 글자 그대로 넣고 뜬다: docker/entrypoint.sh)
  LOGS="$(docker logs "$APP" 2>&1)"
  grep -q "필수 환경 변수가 없습니다: $name " <<< "$LOGS" \
    || fail "$name 이 없을 때 진입점이 막지 않았습니다"
  echo "필수 값 누락 확인: $name 없이 뜨지 않음"
done

echo "성공"
