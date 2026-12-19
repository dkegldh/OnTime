#!/usr/bin/env bash
# 그룹 목록의 다음 회차 쿼리 전후 측정 (#93). 결과 정리는 docs/perf/meetings-next-meeting.md.
#
# 버리는 PostgreSQL 18 컨테이너를 띄워 V1~V3 마이그레이션과 시드를 넣고,
#   1) 지금 인덱스로: 다음 회차 쿼리 변경 전·후(explain.sql), 나머지 회차 쿼리 4개(explain-others.sql),
#      ANALYZE 를 15번 다시 돌리며 다음 회차 쿼리의 실행 계획이 바뀌는지(plan-stability.sql),
#      그룹 인덱스가 없을 때 변경 후 쿼리의 최악 계획(worst-plan.sql)
#   2) 검토한 대안: 인덱스 (group_id, status, meeting_at) 를 넣고 같은 측정, 그리고 회차 쓰기 비용 전후
# 를 잰다. 대안 인덱스는 이득이 작아 넣지 않았다(마이그레이션 없음). 이 스크립트 안에서만 만든다.
# 같은 측정을 7번 돌려 실행 시간(Execution Time)의 중앙값을 낸다. 로컬 DB(docker compose)는 건드리지 않는다.
#
# 사용법: perf/meetings/run.sh        (저장소 루트에서, Docker 필요)
#         KEEP=1 perf/meetings/run.sh  (끝난 뒤 컨테이너를 남겨 직접 살펴보기)
set -euo pipefail

cd "$(dirname "$0")/../.."
NAME=ontime-perf-meetings-pg
DIR=perf/meetings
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
psql_ < "$MIGRATION/V3__add_fine_ledger_group_indexes.sql"
echo "## 시드"
psql_ < "$DIR/seed.sql" | grep -E '^ *(CLOSED|SCHEDULED) ' || true

# 같은 측정을 RUNS 번 돌려 측정 항목(====)마다 실행 시간 중앙값, 읽은 버퍼 수, meetings 스캔 방식을 출력한다.
# meetings 스캔 방식은 계획에서 처음 나오는 meetings 노드다(변경 전 쿼리는 바깥 스캔, 서브쿼리 스캔은 KEEP=1 로 직접 본다).
measure() {
  local file=$1 gid=${2:-0} out=$OUT
  for _ in $(seq "$RUNS"); do psql_ -v gid="$gid" < "$file"; done > "$out" 2>&1
  awk -v runs="$RUNS" '
    /^==== / { key = substr($0, 6); if (!(key in seen)) { seen[key] = 1; order[++n] = key } next }
    /Execution Time/ { t[key] = t[key] " " $3 }
    # 계획 전체에서 읽은 버퍼 수(첫 Buffers 줄이 맨 위 노드의 합계)
    /Buffers:/ && !(key in buf) { b = $0; sub(/^ *Buffers: /, "", b); buf[key] = b }
    /on meetings m[12]_0/ && !(key in scan) { s = $0; sub(/^ *(->  )?/, "", s); sub(/ \(actual.*/, "", s); scan[key] = s }
    END {
      for (i = 1; i <= n; i++) {
        k = order[i]; m = split(t[k], a, " ")
        for (x = 1; x <= m; x++) for (y = x + 1; y <= m; y++) if (a[y] + 0 < a[x] + 0) { tmp = a[x]; a[x] = a[y]; a[y] = tmp }
        printf "  %-36s %8.3f ms   [%s]   %s\n", k, a[int((m + 1) / 2)], buf[k], scan[k]
      }
    }' "$out"
}

# 쓰기 비용(3회, 롤백). 대안 인덱스를 넣으면 회차 생성과 스케줄러의 상태 변경이 얼마나 느려지는지 본다.
write_cost() {
  echo "### 회차 INSERT 9만 행 (그룹 1,000개 생성분)"
  for _ in 1 2 3; do
    psql_ <<'SQL' | grep -E 'Time' | sed -n 2p
\timing on
begin;
insert into meetings (created_at, updated_at, absent_after_minutes, arrival_radius_m, grace_minutes,
    fine_amount, fine_type, meeting_at, latitude, longitude, place_name, status, group_id)
select now(), now(), 60, 200, 5, 3000, 'MONEY', timestamptz '2026-06-01 10:00:00+00' + n * interval '1 day',
    37.4979, 127.0276, '강남역', 'SCHEDULED', g
from generate_series(1, 1000) g, generate_series(0, 89) n;
rollback;
SQL
  done
  echo "### 회차 상태 UPDATE 2만 행 (스케줄러의 SCHEDULED → ONGOING)"
  for _ in 1 2 3; do
    psql_ <<'SQL' | grep -E 'Time' | sed -n 2p
\timing on
begin;
update meetings set status = 'ONGOING', updated_at = now()
where id in (select id from meetings where status = 'SCHEDULED' order by id limit 20000);
rollback;
SQL
  done
}

run_all() {
  echo "### 다음 회차 쿼리"
  measure "$DIR/explain.sql"
  for gid in 151 1; do
    echo "### 나머지 회차 쿼리, 그룹 $gid"
    measure "$DIR/explain-others.sql" "$gid"
  done
}

# ANALYZE 표본이 바뀔 때마다 변경 전·후 쿼리의 실행 시간과 서브쿼리가 쓴 인덱스를 한 줄씩 출력한다.
#   S: (status, meeting_at) 인덱스, G: 그룹 인덱스 (group_id, id), ?: 둘 다 아님
# 서브쿼리 구간은 변경 전이 SubPlan 노드 아래, 변경 후가 Limit 노드 아래다. 그 구간에서 처음 나온 인덱스 이름으로 판별한다.
plan_stability() {
  for i in $(seq 15); do
    psql_ -c 'analyze meetings;'
    psql_ < "$DIR/plan-stability.sql" | awk -v i="$i" '
      /^==== / { q = substr($0, 6); insub = 0; found = 0; idx[q] = "?"; next }
      # 노드 줄만 본다(바깥 Filter 줄의 "(SubPlan 2)" 는 서브쿼리 구간이 아니다)
      /^ *SubPlan [0-9]/ || /Limit \(/ { insub = 1 }
      insub && !found && /idx_meetings_status_meeting_at/ { idx[q] = "S"; found = 1 }
      insub && !found && /idx_meetings_group_id/ { idx[q] = "G"; found = 1 }
      /Execution Time/ { t[q] = $3 }
      END { printf "  #%-2d 변경 전 %9.3f ms (%s)   변경 후 %7.3f ms (%s)\n", i, t["변경 전"], idx["변경 전"], t["변경 후"], idx["변경 후"] }'
  done
}

# 변경 후 쿼리의 최악 계획(worst-plan.sql): 그룹 인덱스가 없어 (status, meeting_at) 인덱스를 약속 시각 순으로 읽는 경우(3회).
worst_plan() {
  for _ in 1 2 3; do
    psql_ < "$DIR/worst-plan.sql" | awk '
      /idx_meetings_status_meeting_at|idx_meetings_group_id/ && scan == "" { s = $0; sub(/^ *(->  )?/, "", s); sub(/ \(actual.*/, "", s); scan = s }
      /Execution Time/ { printf "  %8.3f ms   %s\n", $3, scan }'
  done
}

echo "## 1) 지금 인덱스"
run_all
echo "## 실행 계획 안정성 (ANALYZE 15회)"
plan_stability
echo "## 변경 후 쿼리의 최악 계획 (그룹 인덱스 없음, 3회)"
worst_plan
echo "## 지금 인덱스의 회차 쓰기 비용"
write_cost
# 롤백한 쓰기가 남긴 죽은 행을 치워, 인덱스 크기와 이후 측정에 섞이지 않게 한다
psql_ -c 'vacuum analyze meetings;'

# 검토한 대안(넣지 않음): 그룹별 시작 전 회차 조건에 맞춘 인덱스
psql_ -c 'create index idx_meetings_group_status_meeting_at on meetings (group_id, status, meeting_at);'
psql_ -c 'analyze meetings;'
echo "## 인덱스 크기"
psql_ -c "select indexrelname, pg_size_pretty(pg_relation_size(indexrelid)) from pg_stat_user_indexes where relname = 'meetings' order by 1;"

echo "## 2) 대안 인덱스 (group_id, status, meeting_at) 추가"
run_all
echo "## 대안 인덱스의 회차 쓰기 비용"
write_cost
