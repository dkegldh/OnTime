-- 다중 인스턴스 스케줄러 잠금(ShedLock) 테이블 (#71). ShedLock 문서의 PostgreSQL 정의를 그대로 쓴다.
--
-- lock_until, locked_at 은 CLAUDE.md 시각 규칙(TIMESTAMPTZ)의 예외로 TIMESTAMP 다.
-- JdbcTemplateLockProvider.usingDbTime() 은 PostgreSQL 에서 timezone('utc', CURRENT_TIMESTAMP)(time zone 없는 UTC 값)로
-- 잠금 시각을 쓰고 비교한다. 컬럼이 TIMESTAMPTZ 면 이 값이 세션 time zone(JVM 기본값, 예: Asia/Seoul)으로 해석되어
-- 잠금 만료가 time zone 차이만큼 어긋나고, 세션 time zone 이 다른 인스턴스가 잡힌 잠금을 바로 가져갈 수 있다.
-- 엔티티가 아니라 ShedLock 만 읽고 쓰는 테이블이다.
--
-- 운영 주의: 행을 지우지 않는다. ShedLock 은 한 번 만든 잠금 행을 메모리(WeakHashMap)에 기억하고 그 뒤로는 UPDATE 만 하므로,
-- 행이 지워지면 그 기억이 GC 로 사라지거나 재시작할 때까지 잠금을 얻지 못해 스케줄러가 조용히 건너뛰기만 한다(언제 회복될지
-- 보장할 수 없음). 잠금을 풀어야 하면 lock_until 을 과거로 UPDATE 한다.
create table shedlock (
    name varchar(64) not null,
    lock_until timestamp not null,
    locked_at timestamp not null,
    locked_by varchar(255) not null,
    primary key (name)
);
