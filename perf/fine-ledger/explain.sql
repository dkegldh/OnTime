-- [지금 쿼리] fine_ledger 조회의 실행 계획 (#86). seed.sql 을 넣은 DB 에서 돌린다.
-- 지금 Hibernate 가 보내는 SQL 그대로다(파라미터만 PREPARE 의 $n). FineLedgerRepository 의 쿼리를 바꾸면 여기도 고친다.
-- 변경 전 쿼리는 explain-before.sql.
-- 측정할 그룹은 psql 변수로 받는다. 방장(그룹의 첫 사용자)을 사용자 필터와 잔액 검사에 쓴다.
--   psql -v gid=200 -f explain.sql   # 최근까지 활동한 그룹: 원장이 테이블 뒤쪽에 있음
--   psql -v gid=1   -f explain.sql   # 일찍 끝난 그룹: 원장이 테이블 앞쪽에만 있음
--
-- pgJDBC 는 같은 문장을 5번째 실행부터 서버 쪽 준비문으로 돌리고, PostgreSQL 은 그 뒤 일반 계획(generic plan)을
-- 쓸 수 있다. 일반 계획은 파라미터 값을 모른 채 세우므로 `($2 is null or ...)` 같은 선택 조건을 접지 못한다.
-- 그래서 값마다 세우는 계획(custom)과 일반 계획(generic)을 둘 다 잰다.
\set ON_ERROR_STOP on
\pset pager off

prepare fine_summary(bigint) as
select fl1_0.user_id,(select u2_0.nickname from users u2_0 where u2_0.id=fl1_0.user_id),(select u3_0.profile_image_url from users u3_0 where u3_0.id=fl1_0.user_id),fl1_0.type,fl1_0.reason,m1_0.fine_type,case when fl2_0.id is null then false else true end,count(fl1_0.id),sum(fl1_0.amount) from fine_ledger fl1_0 left join meetings m1_0 on m1_0.id=fl1_0.meeting_id left join fine_ledger fl2_0 on fl2_0.ref_ledger_id=fl1_0.id and fl2_0.type='WAIVE' and fl2_0.group_id=fl1_0.group_id where fl1_0.group_id=$1 group by fl1_0.user_id,fl1_0.type,fl1_0.reason,m1_0.fine_type,case when fl2_0.id is null then false else true end;

prepare fine_ledger_page(bigint, bigint, bigint, bigint, bigint, int) as
select fl1_0.id,fl1_0.type,fl1_0.reason,fl1_0.amount,u1_0.id,u1_0.nickname,m1_0.id,m1_0.meeting_at,rl1_0.id,fl1_0.created_at from fine_ledger fl1_0 join users u1_0 on u1_0.id=fl1_0.user_id left join meetings m1_0 on m1_0.id=fl1_0.meeting_id left join fine_ledger rl1_0 on rl1_0.id=fl1_0.ref_ledger_id where fl1_0.group_id=$1 and ($2::bigint is null or fl1_0.user_id=$3) and ($4::bigint is null or fl1_0.id<$5) order by fl1_0.id desc fetch first $6 rows only;

prepare fine_balance(bigint, bigint) as
select coalesce(sum(case when fl1_0.type='CHARGE' then fl1_0.amount else -fl1_0.amount end),0) from fine_ledger fl1_0 where fl1_0.group_id=$1 and fl1_0.user_id=$2;

select (:gid - 1) * 10 + 1 as uid \gset
-- 커서: 그 그룹 원장의 가운데쯤 id
select id as cursor_id from fine_ledger where group_id = :gid
order by id offset (select count(*) / 2 from fine_ledger where group_id = :gid) limit 1 \gset
\echo 'group' :gid 'user' :uid 'cursor' :cursor_id

\echo '######## plan_cache_mode = force_custom_plan (값마다 계획)'
set plan_cache_mode = force_custom_plan;
\echo '==== 벌금 요약'
explain (analyze, buffers, costs off, summary on) execute fine_summary(:gid);
\echo '==== 원장 내역 첫 페이지 (21행)'
explain (analyze, buffers, costs off, summary on) execute fine_ledger_page(:gid, null, null, null, null, 21);
\echo '==== 원장 내역 커서 페이지'
explain (analyze, buffers, costs off, summary on) execute fine_ledger_page(:gid, null, null, :cursor_id, :cursor_id, 21);
\echo '==== 원장 내역 사용자 필터'
explain (analyze, buffers, costs off, summary on) execute fine_ledger_page(:gid, :uid, :uid, null, null, 21);
\echo '==== 잔액 검사'
explain (analyze, buffers, costs off, summary on) execute fine_balance(:gid, :uid);

\echo '######## plan_cache_mode = force_generic_plan (준비문 일반 계획)'
set plan_cache_mode = force_generic_plan;
\echo '==== 원장 내역 첫 페이지 (generic)'
explain (analyze, buffers, costs off, summary on) execute fine_ledger_page(:gid, null, null, null, null, 21);
\echo '==== 원장 내역 사용자 필터 (generic)'
explain (analyze, buffers, costs off, summary on) execute fine_ledger_page(:gid, :uid, :uid, null, null, 21);
\echo '==== 벌금 요약 (generic)'
explain (analyze, buffers, costs off, summary on) execute fine_summary(:gid);
\echo '==== 잔액 검사 (generic)'
explain (analyze, buffers, costs off, summary on) execute fine_balance(:gid, :uid);
