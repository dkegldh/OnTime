#!/usr/bin/env bash
# fine_ledger 인덱스 전후 측정 (#86). 결과 정리는 docs/perf/fine-ledger-index.md.
#
# 버리는 PostgreSQL 18 컨테이너를 띄워 V1·V2 마이그레이션과 시드를 넣고,
#   1) 변경 전: V3 인덱스 없이 변경 전 쿼리(explain-before.sql)
#   2) 변경 후: V3 인덱스를 넣고 지금 쿼리(explain.sql)
# 를 그룹 3개(1: 일찍 끝난 그룹, 200: 최근 그룹, 2000: 사용자 id 가 가장 큰 그룹)에 대해 잰다.
# 같은 측정을 7번 돌려 실행 시간(Execution Time)의 중앙값을 낸다. 로컬 DB(docker compose)는 건드리지 않는다.
#
# 사용법: perf/fine-ledger/run.sh        (저장소 루트에서, Docker 필요)
#         KEEP=1 perf/fine-ledger/run.sh  (끝난 뒤 컨테이너를 남겨 직접 살펴보기)
set -euo pipefail

cd "$(dirname "$0")/../.."
NAME=ontime-perf-pg
DIR=perf/fine-ledger
MIGRATION=src/main/resources/db/migration
RUNS=7

psql_() { docker exec -i "$NAME" psql -q -U postgres -d ontime -v ON_ERROR_STOP=1 "$@"; }

docker rm -f "$NAME" >/dev/null 2>&1 || true
# 비밀번호 없는 로컬 전용 컨테이너다(포트를 열지 않고 docker exec 로만 접속).
docker run -d --name "$NAME" -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_DB=ontime postgres:18 >/dev/null
OUT=$(mktemp)
trap 'rm -f "$OUT"; [ "${KEEP:-0}" = 1 ] || docker rm -f "$NAME" >/dev/null' EXIT
for i in $(seq 60); do
  docker exec "$NAME" pg_isready -U postgres -d ontime -h 127.0.0.1 >/dev/null 2>&1 && break
  [ "$i" = 60 ] && { echo "PostgreSQL 이 60초 안에 뜨지 않았습니다" >&2; exit 1; }
  sleep 1
done

psql_ < "$MIGRATION/V1__init_schema.sql"
psql_ < "$MIGRATION/V2__create_shedlock.sql"
echo "## 시드"
psql_ < "$DIR/seed.sql" | grep -E '^ *(CHARGE|PAYMENT|WAIVE) ' || true

# 같은 측정을 RUNS 번 돌려 측정 항목(====)마다 실행 시간 중앙값과 원장 스캔 방식을 출력한다.
measure() {
  local file=$1 gid=$2 out=$OUT
  for _ in $(seq "$RUNS"); do psql_ -v gid="$gid" < "$file"; done > "$out" 2>&1
  awk -v runs="$RUNS" '
    /^==== / { key = substr($0, 6); if (!(key in seen)) { seen[key] = 1; order[++n] = key } next }
    /Execution Time/ { t[key] = t[key] " " $3 }
    /on fine_ledger fl1_0/ && !(key in scan) { s = $0; sub(/^ *->  /, "", s); sub(/ \(actual.*/, "", s); scan[key] = s }
    END {
      for (i = 1; i <= n; i++) {
        k = order[i]; m = split(t[k], a, " ")
        for (x = 1; x <= m; x++) for (y = x + 1; y <= m; y++) if (a[y] + 0 < a[x] + 0) { tmp = a[x]; a[x] = a[y]; a[y] = tmp }
        printf "  %-34s %8.3f ms   %s\n", k, a[int((m + 1) / 2)], scan[k]
      }
    }' "$out"
}

# 원장 INSERT 10만 행(PAYMENT, 롤백)의 시간. 인덱스가 늘면 쓰기 비용이 얼마나 느는지 본다.
insert_cost() {
  for _ in 1 2 3; do
    psql_ <<'SQL' | grep -E 'Time' | sed -n 2p
\timing on
begin;
insert into fine_ledger (amount, created_at, type, group_id, user_id)
select 1000, now(), 'PAYMENT', (g % 2000) + 1, ((g % 2000) * 10) + 1 from generate_series(1, 100000) g;
rollback;
SQL
  done
}

for gid in 1 200 2000; do
  echo "## 변경 전 (인덱스 없음, 변경 전 쿼리) 그룹 $gid"
  measure "$DIR/explain-before.sql" "$gid"
done
echo "## 변경 전 원장 INSERT 10만 행 (3회)"
insert_cost
# 롤백한 INSERT 가 남긴 죽은 행을 치워, 인덱스 크기와 이후 측정에 섞이지 않게 한다
psql_ -c 'vacuum analyze fine_ledger;'

psql_ < "$MIGRATION/V3__add_fine_ledger_group_indexes.sql"
psql_ -c 'analyze fine_ledger;'

echo "## 인덱스 크기"
psql_ -c "select indexrelname, pg_size_pretty(pg_relation_size(indexrelid)) from pg_stat_user_indexes where relname = 'fine_ledger' order by 1;"

for gid in 1 200 2000; do
  echo "## 변경 후 (V3 인덱스, 지금 쿼리) 그룹 $gid"
  measure "$DIR/explain.sql" "$gid"
done
echo "## 변경 후 원장 INSERT 10만 행 (3회)"
insert_cost
