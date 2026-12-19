-- 변경 후 다음 회차 쿼리의 최악 계획 (#93). run.sh 가 3번 돌린다.
-- 그룹 인덱스 (group_id, id) 를 트랜잭션 안에서 지워, 플래너가 (status, meeting_at) 인덱스를 약속 시각 순으로 읽으며
-- 그룹 조건을 거르는 계획을 쓰게 한다. 지금 인덱스로는 플래너가 이 계획을 고르지 않았지만(plan-stability.sql),
-- 골랐을 때 얼마나 느린지 본다. 끝나면 롤백해 인덱스를 되돌린다.
\set ON_ERROR_STOP on
\pset pager off
select array_agg(g) as gids from generate_series(1, 1961, 40) g \gset
\set now '''2026-01-01 00:00:00+00'''
begin;
drop index idx_meetings_group_id;
explain (analyze, costs off) select mg1_0.id, n1_0.c0, n1_0.c1 from meeting_groups mg1_0 join lateral (select m1_0.id, m1_0.meeting_at from meetings m1_0 where m1_0.group_id=mg1_0.id and m1_0.status='SCHEDULED' and m1_0.meeting_at>:now order by m1_0.meeting_at, m1_0.id fetch first 1 rows only) n1_0(c0, c1) on true where mg1_0.id = any(:'gids');
rollback;
