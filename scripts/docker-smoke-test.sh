#!/usr/bin/env bash
# Docker 이미지 실행 확인 (#103).
# 이미지를 PostgreSQL·Redis 컨테이너와 함께 운영(prod) 프로필로 띄우고 헬스 체크가 ok 인지 본다.
# Flyway 마이그레이션, ddl-auto validate, 빠진 설정(환경 변수)이 있으면 애플리케이션이 뜨지 않아 실패한다.
#
# 사용: scripts/docker-smoke-test.sh [이미지]   (기본: ontime-backend:local)
# 모든 값은 이 확인에만 쓰는 더미 값이다. 실제 비밀값이 아니다.
set -euo pipefail

IMAGE="${1:-ontime-backend:local}"
PREFIX="ontime-smoke-$$"
NETWORK="$PREFIX"
DB="$PREFIX-db"
REDIS="$PREFIX-redis"
APP="$PREFIX-app"
STARTUP_TIMEOUT_SECONDS=120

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

docker network create "$NETWORK" > /dev/null

docker run -d --name "$DB" --network "$NETWORK" \
  -e POSTGRES_DB=ontime -e POSTGRES_USER=ontime -e POSTGRES_PASSWORD=smoke-test-only \
  -e TZ=UTC \
  postgres:18 > /dev/null
docker run -d --name "$REDIS" --network "$NETWORK" redis:7.4 > /dev/null

echo "PostgreSQL 준비를 기다리는 중..."
for _ in $(seq 1 60); do
  if docker exec "$DB" pg_isready -U ontime -d ontime > /dev/null 2>&1; then
    break
  fi
  sleep 1
done
docker exec "$DB" pg_isready -U ontime -d ontime > /dev/null || fail "PostgreSQL 이 뜨지 않았습니다"

# 서명 키는 실행마다 랜덤으로 만든다 (UTF-8 32바이트 이상이어야 함)
JWT_SECRET_KEY="$(head -c 48 /dev/urandom | base64 | tr -d '\n')"

# SPRING_PROFILES_ACTIVE 는 주지 않는다. 이미지 기본값(prod)으로 뜨는지 확인한다.
docker run -d --name "$APP" --network "$NETWORK" -p 127.0.0.1::8080 \
  -e DB_URL="jdbc:postgresql://$DB:5432/ontime" \
  -e DB_USERNAME=ontime \
  -e DB_PASSWORD=smoke-test-only \
  -e REDIS_HOST="$REDIS" \
  -e FRONTEND_URL=https://app.example.com \
  -e JWT_SECRET_KEY="$JWT_SECRET_KEY" \
  -e GOOGLE_CLIENT_ID=smoke-dummy -e GOOGLE_CLIENT_SECRET=smoke-dummy \
  -e KAKAO_CLIENT_ID=smoke-dummy -e KAKAO_CLIENT_SECRET=smoke-dummy \
  "$IMAGE" > /dev/null

PORT="$(docker port "$APP" 8080/tcp | head -n 1 | awk -F: '{print $NF}')"
URL="http://127.0.0.1:$PORT/api/v1/health"

echo "애플리케이션 시작을 기다리는 중... ($URL)"
BODY=""
for _ in $(seq 1 "$STARTUP_TIMEOUT_SECONDS"); do
  if [ "$(docker inspect -f '{{.State.Running}}' "$APP")" != "true" ]; then
    fail "애플리케이션 컨테이너가 종료됐습니다"
  fi
  if BODY="$(curl -fsS "$URL" 2> /dev/null)"; then
    break
  fi
  sleep 1
done

[ -n "$BODY" ] || fail "${STARTUP_TIMEOUT_SECONDS}초 안에 헬스 체크가 응답하지 않았습니다"
[ "$BODY" = '{"status":"ok"}' ] || fail "헬스 체크 응답이 다릅니다: $BODY"

# 로그를 먼저 받아 둔다. pipefail 에서 grep -q 가 먼저 끝나면 docker logs 가 SIGPIPE 로 실패해 결과가 뒤집힌다.
APP_LOGS="$(docker logs "$APP" 2>&1)"
grep -q 'profile is active: "prod"' <<< "$APP_LOGS" || fail "prod 프로필로 뜨지 않았습니다"
[ "$(docker exec "$APP" id -u)" != "0" ] || fail "root 사용자로 실행 중입니다"
MIGRATIONS="$(docker exec "$DB" psql -U ontime -d ontime -tAc \
  "select count(*) from flyway_schema_history where success")"
[ "$MIGRATIONS" -gt 0 ] || fail "Flyway 마이그레이션 기록이 없습니다"

echo "성공: $BODY (prod 프로필, root 아닌 사용자, Flyway 마이그레이션 $MIGRATIONS 개 적용)"
