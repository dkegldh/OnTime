-- fine_ledger 조회 성능 측정용 시드 (#86). 빈 스키마(V1, V2 적용 직후)에 넣는다. 운영·로컬 DB 에 돌리지 않는다.
--
-- 규모: 사용자 20,000 / 그룹 2,000(그룹당 10명) / 회차 100,000(그룹당 매주 50회, 모두 끝남) / 참석 1,000,000
--       원장 약 53만 행 = CHARGE(지각·결석 30%) + WAIVE(CHARGE 의 10%) + PAYMENT(멤버당 10회)
-- 원장은 실제처럼 시각 순으로 여러 그룹의 행이 섞여 쌓이도록 created_at 순서로 넣는다.
-- (한 그룹의 행이 테이블 곳곳에 흩어져 있어야 인덱스 유무의 차이가 현실적으로 드러난다)
\set ON_ERROR_STOP on
\timing on

begin;

insert into users (created_at, updated_at, nickname)
select now(), now(), '사용자' || u
from generate_series(1, 20000) u;

insert into meeting_groups (created_at, updated_at, absent_after_minutes, arrival_radius_m,
    grace_minutes, fine_amount, fine_type, meeting_time, name, latitude, longitude, place_name,
    start_date, type, version)
select now(), now(), 60, 200, 5, 3000, 'MONEY', '19:00', '그룹' || g, 37.4979, 127.0276, '강남역',
    date '2024-01-01', 'ONE_TIME', 0
from generate_series(1, 2000) g;

-- 그룹 g 의 멤버: 사용자 (g-1)*10+1 .. g*10, 첫 사람이 방장
insert into group_members (created_at, updated_at, role, group_id, user_id)
select now(), now(), case when i = 1 then 'OWNER' else 'MEMBER' end, g, (g - 1) * 10 + i
from generate_series(1, 2000) g, generate_series(1, 10) i;

-- 회차: 그룹마다 매주 50회. 시작 주는 그룹마다 0~199주로 다르다(전체 249주).
-- 그래서 일찍 끝난 그룹(예: 1번, 0~49주)의 원장은 테이블 앞쪽에만, 최근 그룹(예: 200번, 199~248주)은 뒤쪽에만 있다.
insert into meetings (created_at, updated_at, absent_after_minutes, arrival_radius_m,
    grace_minutes, fine_amount, fine_type, meeting_at, latitude, longitude, place_name, status,
    group_id)
select now(), now(), 60, 200, 5, 3000, 'MONEY',
    timestamptz '2024-01-01 10:00:00+00' + ((g - 1) % 200 + n - 1) * interval '7 days'
        + (g % 7) * interval '1 day' + (g % 24) * interval '1 hour',
    37.4979, 127.0276, '강남역', 'CLOSED', g
from generate_series(1, 2000) g, generate_series(1, 50) n
order by 8, g;

-- 참석: 회차마다 그룹 멤버 10명. 70% ARRIVED, 20% LATE_ARRIVED, 10% ABSENT (결정적인 해시로 나눔)
insert into attendances (created_at, updated_at, status, version, meeting_id, user_id)
select m.meeting_at, m.meeting_at,
    case when h < 70 then 'ARRIVED' when h < 90 then 'LATE_ARRIVED' else 'ABSENT' end,
    0, m.id, gm.user_id
from meetings m
join group_members gm on gm.group_id = m.group_id
cross join lateral (select abs(hashtext(m.id || ':' || gm.user_id)) % 100 as h) x
order by m.meeting_at, m.id, gm.user_id;

-- 원장 행을 시각 순서대로 id 를 매겨 넣는다. WAIVE 는 원래 CHARGE 를 가리켜야 하므로 id 를 미리 계산한다.
create temp table ledger_src as
select a.updated_at + interval '2 hours' as at, 'CHARGE' as type,
    case when a.status = 'ABSENT' then 'ABSENT' else 'LATE' end as reason,
    case when a.status = 'ABSENT' then 6000 else 3000 end as amount,
    a.id as attendance_id, m.group_id, m.id as meeting_id, a.user_id
from attendances a join meetings m on m.id = a.meeting_id
where a.status in ('LATE_ARRIVED', 'ABSENT')
union all
-- 멤버마다 5회차 간격으로 납부 1회 (10회)
select m.meeting_at + interval '3 days', 'PAYMENT', null, 3000, null, m.group_id, null, gm.user_id
from (
    select m.*, row_number() over (partition by group_id order by meeting_at) as n from meetings m
) m
join group_members gm on gm.group_id = m.group_id
where m.n % 5 = 0;

-- CHARGE 의 10% 를 하루 뒤에 면제
insert into ledger_src
select at + interval '1 day', 'WAIVE', null, amount, attendance_id, group_id, meeting_id, user_id
from ledger_src
where type = 'CHARGE' and attendance_id % 10 = 0;

create temp table ledger_ordered as
select row_number() over (order by at, group_id, user_id, type) as id, *
from ledger_src;

insert into fine_ledger (id, amount, created_at, reason, type, attendance_id, group_id, meeting_id,
    ref_ledger_id, user_id)
select l.id, l.amount, l.at, l.reason, l.type, l.attendance_id, l.group_id, l.meeting_id, c.id,
    l.user_id
from ledger_ordered l
left join ledger_ordered c
    on l.type = 'WAIVE' and c.type = 'CHARGE' and c.attendance_id = l.attendance_id
order by l.id;

select setval(pg_get_serial_sequence('fine_ledger', 'id'), (select max(id) from fine_ledger));

commit;

analyze;

select type, count(*) from fine_ledger group by type order by type;
select count(*) as attendances from attendances;
