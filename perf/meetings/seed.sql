-- 그룹 목록의 다음 회차 쿼리 측정용 시드 (#93). 빈 스키마(V1~V3 적용 직후)에 넣는다. 운영·로컬 DB 에 돌리지 않는다.
--
-- 규모: 사용자 10,000 / 그룹 2,000(정기 모임, 그룹당 멤버 5명) / 회차 180,000 / 참석 900,000
-- - 정기 모임은 기간이 최대 90일이라 한 그룹의 회차는 많아야 90개다. 모든 그룹을 최대치(매일, 90일)로 둔다.
-- - 그룹마다 시작일이 2025-07-01 + 0~299일로 다르다. 측정 시각(2026-01-01 00:00Z) 기준으로
--   끝난 그룹(모두 CLOSED), 진행 중인 그룹(앞쪽 CLOSED, 뒤쪽 SCHEDULED), 아직 시작 전인 그룹(모두 SCHEDULED)이 섞인다.
-- - 정기 모임은 그룹을 만들 때 회차를 한꺼번에 저장하므로, 한 그룹의 회차는 id 가 연속이고 테이블에서도 모여 있다.
--   그룹 생성 순서(시작일 순)대로 넣는다.
\set ON_ERROR_STOP on
\timing on

begin;

insert into users (created_at, updated_at, nickname)
select now(), now(), '사용자' || u
from generate_series(1, 10000) u;

insert into meeting_groups (created_at, updated_at, absent_after_minutes, arrival_radius_m,
    grace_minutes, days_of_week, end_date, fine_amount, fine_type, meeting_time, name, latitude,
    longitude, place_name, start_date, type, version)
select now(), now(), 60, 200, 5, 127,
    date '2025-07-01' + (g - 1) % 300 + 89, 3000, 'MONEY', '19:00', '그룹' || g,
    37.4979, 127.0276, '강남역', date '2025-07-01' + (g - 1) % 300, 'RECURRING', 0
from generate_series(1, 2000) g;

-- 그룹 g 의 멤버: 사용자 (g-1)*5+1 .. g*5, 첫 사람이 방장
insert into group_members (created_at, updated_at, role, group_id, user_id)
select now(), now(), case when i = 1 then 'OWNER' else 'MEMBER' end, g, (g - 1) * 5 + i
from generate_series(1, 2000) g, generate_series(1, 5) i;

-- 회차: 그룹마다 시작일부터 매일 19:00 KST(10:00Z) 90회. 측정 시각 전이면 CLOSED, 뒤면 SCHEDULED.
-- 그룹 생성 순서(시작일, 그룹 id)대로 그룹의 회차를 한꺼번에 넣는다.
insert into meetings (created_at, updated_at, absent_after_minutes, arrival_radius_m,
    grace_minutes, fine_amount, fine_type, meeting_at, latitude, longitude, place_name, status,
    group_id)
select now(), now(), 60, 200, 5, 3000, 'MONEY', at, 37.4979, 127.0276, '강남역',
    case when at < timestamptz '2026-01-01 00:00:00+00' then 'CLOSED' else 'SCHEDULED' end, g
from generate_series(1, 2000) g, generate_series(0, 89) n,
    lateral (select timestamptz '2025-07-01 10:00:00+00' + ((g - 1) % 300 + n) * interval '1 day' as at) t
order by (g - 1) % 300, g, n;

-- 참석: 회차마다 그룹 멤버 5명. 끝난 회차는 ARRIVED, 시작 전 회차는 READY.
insert into attendances (created_at, updated_at, status, version, meeting_id, user_id)
select now(), now(), case when m.status = 'CLOSED' then 'ARRIVED' else 'READY' end, 0, m.id, gm.user_id
from meetings m
join group_members gm on gm.group_id = m.group_id
order by m.id, gm.user_id;

commit;

vacuum analyze;

select status, count(*) from meetings group by status order by status;
