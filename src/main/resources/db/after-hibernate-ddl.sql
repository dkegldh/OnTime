-- Hibernate DDL(ddl-auto) 뒤에 실행되는 스키마 보강. 애플리케이션을 띄울 때마다 실행되므로 모든 문장은 다시 실행해도 안전해야 한다.
-- (스키마가 안정되면 Flyway 로 옮긴다)

-- 벌금 원장: 참석 행당 지각/결석 CHARGE 1행. WAIVE/PAYMENT 는 같은 참석 행을 가리켜도 된다.
-- JPA @Index(unique = true) 는 UNIQUE 제약(add constraint ... unique)으로 만들어져 WHERE 를 붙일 수 없으므로 여기서 만든다.
CREATE UNIQUE INDEX IF NOT EXISTS uk_fine_ledger_charge_attendance
    ON fine_ledger (attendance_id)
    WHERE type = 'CHARGE';

-- 빠지기 신청: 참석 행당 대기(PENDING) 신청 1개. 거절·취소된 신청은 남기고 다시 신청할 수 있다.
CREATE UNIQUE INDEX IF NOT EXISTS uk_excuse_requests_pending_attendance
    ON excuse_requests (attendance_id)
    WHERE status = 'PENDING';

-- 벌금 원장: CHARGE 당 면제(WAIVE) 1행. (전액 면제만 있으므로 두 번째 면제는 잔액을 이중으로 줄인다)
CREATE UNIQUE INDEX IF NOT EXISTS uk_fine_ledger_waive_ref
    ON fine_ledger (ref_ledger_id)
    WHERE type = 'WAIVE';
