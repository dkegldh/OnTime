-- 그룹 목록의 다음 회차 쿼리 실행 계획 (#93). seed.sql 을 넣은 DB 에서 돌린다.
--
-- SQL 은 Hibernate 가 실제로 보내는 문장(SQL 로그)이다. 파라미터만 PREPARE 의 $n 으로 바꿨다.
-- 단, `group_id in (?, ?, ...)` 는 `= any($1)` 로 썼다. PostgreSQL 은 IN 목록을 같은 `= ANY(배열)` 조건으로 바꿔
-- 계획하므로 실행 계획은 같다. MeetingRepository.findNextByGroupIds 를 바꾸면 여기도 고친다.
--   변경 전(#90): 시작 전 회차를 모두 읽고 행마다 min(meeting_at) 상관 서브쿼리
--   변경 후(#93): 그룹마다 LATERAL 서브쿼리로 회차 1개 (order by meeting_at, id, fetch first 1)
--
-- 측정 시각(now)은 2026-01-01 00:00Z 로 고정한다. 그룹은 두 가지로 잰다.
--   그룹 50개: 한 페이지 최대치. 1, 41, 81, ..., 1961 (끝난·진행 중·시작 전 그룹이 섞임)
--   그룹 1개: 151 (진행 중, 시작 전 회차 56개). 그룹 하나뿐인 사용자의 목록
-- 값마다 세우는 계획(custom)과 준비문 일반 계획(generic)을 둘 다 잰다(#86 과 같은 이유).
\set ON_ERROR_STOP on
\pset pager off

prepare next_before(bigint[], varchar, timestamptz, varchar, timestamptz) as
select m1_0.group_id, m1_0.id, m1_0.meeting_at from meetings m1_0 where m1_0.group_id = any($1) and m1_0.status=$2 and m1_0.meeting_at>$3 and m1_0.meeting_at=( select min(m2_0.meeting_at) from meetings m2_0 where m2_0.group_id=m1_0.group_id and m2_0.status=$4 and m2_0.meeting_at>$5 );

prepare next_after(varchar, timestamptz, bigint[]) as
select mg1_0.id, n1_0.c0, n1_0.c1 from meeting_groups mg1_0 join lateral (select m1_0.id, m1_0.meeting_at from meetings m1_0 where m1_0.group_id=mg1_0.id and m1_0.status=$1 and m1_0.meeting_at>$2 order by m1_0.meeting_at, m1_0.id fetch first 1 rows only) n1_0(c0, c1) on true where mg1_0.id = any($3);

\set now '''2026-01-01 00:00:00+00'''
select array_agg(g) as gids50 from generate_series(1, 1961, 40) g \gset
\set gids1 '{151}'

\echo '######## plan_cache_mode = force_custom_plan (값마다 계획)'
set plan_cache_mode = force_custom_plan;
\echo '==== 변경 전, 그룹 50개'
explain (analyze, buffers, costs off, summary on) execute next_before(:'gids50', 'SCHEDULED', :now, 'SCHEDULED', :now);
\echo '==== 변경 후, 그룹 50개'
explain (analyze, buffers, costs off, summary on) execute next_after('SCHEDULED', :now, :'gids50');
\echo '==== 변경 전, 그룹 1개'
explain (analyze, buffers, costs off, summary on) execute next_before(:'gids1', 'SCHEDULED', :now, 'SCHEDULED', :now);
\echo '==== 변경 후, 그룹 1개'
explain (analyze, buffers, costs off, summary on) execute next_after('SCHEDULED', :now, :'gids1');

\echo '######## plan_cache_mode = force_generic_plan (준비문 일반 계획)'
set plan_cache_mode = force_generic_plan;
\echo '==== 변경 전, 그룹 50개 (generic)'
explain (analyze, buffers, costs off, summary on) execute next_before(:'gids50', 'SCHEDULED', :now, 'SCHEDULED', :now);
\echo '==== 변경 후, 그룹 50개 (generic)'
explain (analyze, buffers, costs off, summary on) execute next_after('SCHEDULED', :now, :'gids50');
\echo '==== 변경 전, 그룹 1개 (generic)'
explain (analyze, buffers, costs off, summary on) execute next_before(:'gids1', 'SCHEDULED', :now, 'SCHEDULED', :now);
\echo '==== 변경 후, 그룹 1개 (generic)'
explain (analyze, buffers, costs off, summary on) execute next_after('SCHEDULED', :now, :'gids1');
