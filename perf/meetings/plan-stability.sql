-- 다음 회차 쿼리의 실행 계획이 통계(ANALYZE 표본)에 따라 바뀌는지 본다 (#93). run.sh 가 ANALYZE 를 다시 돌리며 반복한다.
-- 변경 전 쿼리는 서브쿼리에 그룹 인덱스를 쓰면 약 30ms, (status, meeting_at) 인덱스를 쓰면 약 5초였다.
-- 출력: 쿼리마다 실행 시간과, 서브쿼리가 (status, meeting_at) 인덱스를 썼는지(S) 그룹 인덱스를 썼는지(G).
\set ON_ERROR_STOP on
\pset pager off
select array_agg(g) as gids from generate_series(1, 1961, 40) g \gset
\set now '''2026-01-01 00:00:00+00'''
\echo '==== 변경 전'
explain (analyze, costs off) select m1_0.group_id, m1_0.id, m1_0.meeting_at from meetings m1_0 where m1_0.group_id = any(:'gids') and m1_0.status='SCHEDULED' and m1_0.meeting_at>:now and m1_0.meeting_at=( select min(m2_0.meeting_at) from meetings m2_0 where m2_0.group_id=m1_0.group_id and m2_0.status='SCHEDULED' and m2_0.meeting_at>:now );
\echo '==== 변경 후'
explain (analyze, costs off) select mg1_0.id, n1_0.c0, n1_0.c1 from meeting_groups mg1_0 join lateral (select m1_0.id, m1_0.meeting_at from meetings m1_0 where m1_0.group_id=mg1_0.id and m1_0.status='SCHEDULED' and m1_0.meeting_at>:now order by m1_0.meeting_at, m1_0.id fetch first 1 rows only) n1_0(c0, c1) on true where mg1_0.id = any(:'gids');
