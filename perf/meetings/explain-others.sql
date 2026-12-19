-- 그룹 단위 "시작 전 회차" 조건을 쓰는 나머지 쿼리 4개의 실행 계획 (#93). 이번에 바꾸지 않았다.
-- 인덱스 (group_id, status, meeting_at) 후보가 이 쿼리들에 이득이 있는지 보려고 잰다.
-- SQL 은 Hibernate 가 실제로 보내는 문장(SQL 로그)이고, 파라미터만 PREPARE 의 $n 이다.
-- UPDATE, DELETE 는 트랜잭션 안에서 재고 롤백한다.
--   psql -v gid=151 -f explain-others.sql   # 진행 중인 그룹: 끝난 회차 34개 + 시작 전 회차 56개
--   psql -v gid=1   -f explain-others.sql   # 끝난 그룹: 회차 90개가 모두 CLOSED
\set ON_ERROR_STOP on
\pset pager off

prepare find_upcoming(bigint, varchar, timestamptz) as
select m1_0.id, m1_0.absent_after_minutes, m1_0.arrival_radius_m, m1_0.grace_minutes, m1_0.created_at, m1_0.fine_amount, m1_0.fine_type, m1_0.penalty_text, m1_0.group_id, m1_0.meeting_at, m1_0.latitude, m1_0.longitude, m1_0.place_name, m1_0.status, m1_0.updated_at from meetings m1_0 where m1_0.group_id=$1 and m1_0.status=$2 and m1_0.meeting_at>$3;

prepare exists_in_progress(bigint, varchar, varchar, timestamptz) as
select case when count(m1_0.id)>0 then true else false end from meetings m1_0 where m1_0.group_id=$1 and ( m1_0.status=$2 or ( m1_0.status=$3 and m1_0.meeting_at<=$4 ) );

prepare update_upcoming_rules(varchar, timestamptz, bigint, varchar, timestamptz) as
update meetings m1_0 set place_name=$1, latitude=37.5006, longitude=127.0364, grace_minutes=10, absent_after_minutes=90, arrival_radius_m=300, fine_type='MONEY', fine_amount=5000, penalty_text=null, updated_at=$2 where m1_0.group_id=$3 and m1_0.status=$4 and m1_0.meeting_at>$5;

prepare delete_upcoming(bigint, bigint, varchar, timestamptz) as
delete from attendances a1_0 where a1_0.user_id=$1 and a1_0.meeting_id in (select m2_0.id from meetings m2_0 where m2_0.group_id=$2 and m2_0.status=$3 and m2_0.meeting_at>$4);

\set now '''2026-01-01 00:00:00+00'''
select (:gid - 1) * 5 + 2 as uid \gset

\echo '######## plan_cache_mode = force_custom_plan (값마다 계획)'
set plan_cache_mode = force_custom_plan;
\echo '==== 시작 전 회차 (findUpcoming)'
explain (analyze, buffers, costs off, summary on) execute find_upcoming(:gid, 'SCHEDULED', :now);
\echo '==== 진행 중 회차 검사 (existsInProgress)'
explain (analyze, buffers, costs off, summary on) execute exists_in_progress(:gid, 'ONGOING', 'SCHEDULED', :now);
begin;
\echo '==== 규칙 스냅샷 반영 (updateUpcomingRules)'
explain (analyze, buffers, costs off, summary on) execute update_upcoming_rules('역삼역', :now, :gid, 'SCHEDULED', :now);
rollback;
begin;
\echo '==== 나간 멤버 참석 정리 (deleteUpcoming)'
explain (analyze, buffers, costs off, summary on) execute delete_upcoming(:uid, :gid, 'SCHEDULED', :now);
rollback;

\echo '######## plan_cache_mode = force_generic_plan (준비문 일반 계획)'
set plan_cache_mode = force_generic_plan;
\echo '==== 시작 전 회차 (generic)'
explain (analyze, buffers, costs off, summary on) execute find_upcoming(:gid, 'SCHEDULED', :now);
\echo '==== 진행 중 회차 검사 (generic)'
explain (analyze, buffers, costs off, summary on) execute exists_in_progress(:gid, 'ONGOING', 'SCHEDULED', :now);
begin;
\echo '==== 규칙 스냅샷 반영 (generic)'
explain (analyze, buffers, costs off, summary on) execute update_upcoming_rules('역삼역', :now, :gid, 'SCHEDULED', :now);
rollback;
begin;
\echo '==== 나간 멤버 참석 정리 (generic)'
explain (analyze, buffers, costs off, summary on) execute delete_upcoming(:uid, :gid, 'SCHEDULED', :now);
rollback;
