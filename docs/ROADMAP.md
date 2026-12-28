# 진행 상황

> 단계가 끝날 때마다 체크하고, 현재 단계를 갱신합니다.
> 각 하위 항목은 GitHub 이슈 하나 단위입니다.

**현재 단계: Phase 6**

### Phase 0. 초기 세팅 ✅
- [x] Docker Compose(PostgreSQL, Redis), 공통 예외 처리, Swagger, 헬스 체크

### Phase 1. 기본 CRUD (인증 없이) ✅
목표: JPA 엔티티, 연관관계, DTO, 검증, 예외 처리, 기본 테스트에 익숙해지기
- [x] 임시 사용자: 개발용 사용자 생성 API, `X-User-Id` 헤더 + `@LoginUser` ArgumentResolver
- [x] 그룹 CRUD: 생성(일회성 약속), 목록, 상세, 수정, 삭제
- [x] 그룹 참여: 초대 코드 생성, 코드로 참여, 나가기, 멤버 목록
- [x] 권한: 방장 전용 기능(수정, 삭제, 초대 코드 발급) 검사

완료 조건: Swagger에서 그룹을 만들고, 다른 사용자로 초대 코드 참여까지 할 수 있다.

### Phase 2. 핵심 도메인 로직 ✅
목표: 상태 전이를 엔티티에 담기, `Clock` 으로 시간 테스트하기
- [x] 회차 상세 조회 (멤버별 상태)
- [x] 출발 (READY → MOVING), 버튼 활성 시간(약속 3시간 전) 검사
- [x] 도착 (반경 검증, 지각 여부 판정 → ARRIVED / LATE_ARRIVED)
- [x] 상태 전이 경계값 테스트 (유예시간 정각, 1초 전후)

완료 조건: 일회성 약속에서 출발, 도착, 지각 후 도착이 규칙대로 동작한다.

### Phase 3. 정기 모임과 벌금 ✅
목표: 배치성 로직, 원장 설계, 집계 쿼리
- [x] 정기 모임 생성 (기간, 요일 배열 → 회차 일괄 생성, 규칙 스냅샷)
- [x] 지각/결석 처리 스케줄러 (`@Scheduled`, 회차 단위 트랜잭션)
  - `READY/MOVING → LATE`, `LATE → ABSENT`, 회차 `SCHEDULED → ONGOING → CLOSED`
- [x] 벌금 원장 부과 (append-only, 부분 유니크 인덱스)
  - 스케줄러가 확정됐는데 지각/결석 CHARGE가 없는 행에 부과 (스케줄러보다 먼저 도착해 LATE를 거치지 않은 `LATE_ARRIVED` 포함)
  - 확정될 때 참석 행당 1회: `LATE_ARRIVED` 1배, `ABSENT` 2배. `LATE` 동안은 부과하지 않음
  - 원장 행에 사유(`LATE` / `ABSENT`) 기록
- [x] 벌금 요약, 원장 내역 (커서 페이지네이션)
  - 벌칙(TEXT) 그룹은 결석 1건을 벌칙 2회로 환산

완료 조건: 정기 모임에서 지각한 멤버에게 벌금이 자동으로 쌓이고 요약에 보인다.

### Phase 4. 인증 ✅
목표: OAuth2, JWT, Redis
- [x] 구글, 카카오 OAuth2 로그인
- [x] JWT 발급/재발급, 리프레시 토큰 Redis 저장, 로그아웃
- [x] `@LoginUser` 를 JWT 기반으로 교체, `X-User-Id` 와 개발용 사용자 API 제거
- [x] `GET /api/v1/users/me`, `PATCH /api/v1/users/me` (닉네임 변경: 첫 로그인(`newUser=true`) 뒤 닉네임 설정 화면에서 사용)

완료 조건: 소셜 로그인 후 받은 토큰으로 Phase 1~3 기능을 그대로 쓸 수 있다.

### Phase 5. 운영 기능 ✅
- [x] 미리 빠지기 신청과 승인 (#52)
- [x] 벌금 면제, 납부 확인 (#54)
- [x] 그룹 규칙 수정 (#57, 시작 전 회차에만 반영)
- [x] 진행 중인 회차가 있으면 그룹 삭제 거절 (#36, 약속 도중 그룹 삭제로 확정 전 벌금을 피하는 것 방지)
- [x] 소셜 첫 가입 닉네임 정규화에서 저장할 수 없는 문자 정리 (#48, 제공자 닉네임에 NUL 이 있으면 가입이 계속 실패. 닉네임 변경과 같은 판정을 공유)
- [x] 닉네임 앞뒤의 보이지 않는 문자(BOM, NBSP, 폭 없는 공백)도 지우기 (#50, 우선순위 낮음, 배포 전까지. 닉네임 변경의 길이 계산도 바뀜)
- [x] 그룹 수정에서 바뀐 뒤 규칙 검사 실패 시 규칙별 안내 메시지 (#59, `handleBusiness` 가 `BusinessException` 의 메시지를 쓰고, 수정도 생성과 같은 `필드 이름: 문구` 로 응답)
- [x] 낙관적 락 충돌 → `409 CONCURRENT_UPDATE` 매핑 테스트 (#61 에서 확인: #13 에서 추가된 `GlobalExceptionHandlerTest.optimisticLockFailure_duringRequest_respondsConcurrentUpdate` 가 MVC 요청 처리 중 `ObjectOptimisticLockingFailureException` 을 409로 바꾸는지 이미 검증하고, 핸들러를 지우면 실패함. 실제 버전 충돌이 이 예외로 나는지는 커밋 시점 경합인 `MeetingGroupRuleUpdateTest` 의 `*CommitsFirst_*` 3개(그룹 수정·삭제), `ExcuseRequestConcurrencyTest.approve_*CommitsAfterApproveLoaded_optimisticLockFailure` 3개(빠지기 승인), merge 시 버전 불일치인 `GroupMemberConcurrencyTest.reissue_withStaleVersion_failsAndKeepsFirstCode` 가 결정적으로 확인. 도착 버튼 vs 스케줄러는 Phase 6 참고)

### Phase 6. 심화
목표: 포트폴리오 트러블슈팅 글 만들기 (문제 재현 → 원인 → 해결 → 수치)
- [x] 동시성: 도착 버튼 vs 스케줄러 낙관적 락, 동시성 테스트 (#63: `AttendanceDeadlineConcurrencyTest` 의 도착 쪽 검증을 409로 바뀌는 하위 타입 `ObjectOptimisticLockingFailureException` 으로 좁힘. 스케줄러 쪽은 응답이 없고 `AttendanceDeadlineScheduler` 가 회차 처리 실패를 모두 회차 단위로 넘기되, 부모 타입 `OptimisticLockingFailureException` 이면 예상된 충돌로 info 로그만 남기므로 부모 타입까지 확인. `ArriveConcurrentUpdateResponseTest` 가 바깥 트랜잭션 없이 MockMvc 요청 경로에서 409 `CONCURRENT_UPDATE` 응답, LATE 유지, 재시도 시 LATE_ARRIVED 를 확인)
- [x] 결석 직전 도착 충돌의 안내 문구 (#65: 출발도 같은 원인이라 함께 처리. 충돌하면 `AttendanceButtonService` 가 새 트랜잭션으로 한 번 다시 판정해 그 시점에 처음 누른 것과 같은 응답을 줌. 유예 뒤 도착 충돌은 바로 LATE_ARRIVED, 결석 직전 도착·유예 끝 직전 출발 충돌은 바로 `INVALID_STATE`, 재판정도 충돌하면 409 `CONCURRENT_UPDATE`. `AttendanceButtonConflictTest` 가 MockMvc 요청 경로에서 확인)
- [x] 중복 요청 방지: `Idempotency-Key` + Redis (그룹 생성·출발·도착·납부 기록, #79)
- [x] 스키마 계약 테스트 (#69, #67 후속: `ddl-auto: validate` 는 테이블·컬럼·타입만 보고 제약·인덱스·길이는 보지 않아, 이름이 자동으로 붙는 enum CHECK 10개(7개 테이블, `attendances_status_check` 등)와 Hibernate 자동 이름 FK 12개(`FK3i5ab...` 등)가 마이그레이션에서 빠져도 통과했음. `SchemaContractTest` 가 PostgreSQL 카탈로그에서 테이블·컬럼·제약·인덱스·시퀀스와 뷰·트리거·함수·타입·확장·스키마를 한 줄씩 뽑아 기준 파일과 줄 단위로 비교. 임시 V2 로 enum CHECK·자동 이름 FK 삭제, 부분 인덱스 `WHERE` 변경, `ON DELETE CASCADE` 제거, NOT NULL 제거와 NOT VALID 전환, 컬럼 길이·정렬 규칙 변경, 인덱스·ENUM 타입·트리거·다른 스키마 테이블 추가, identity 증가값 변경, UNLOGGED 전환 14가지를 넣어 모두 실패함을 확인)
- [x] 다중 인스턴스 스케줄러: ShedLock (#71: ShedLock 7.12.0 JDBC provider + `usingDbTime`, `lockAtMostFor 55s`/`lockAtLeastFor 30s`. 잠금은 중복 실행을 줄이는 앞단이고 정합성은 기존 DB 방어가 지킴. `shedlock` 시각 컬럼은 ShedLock 의 PostgreSQL SQL(`timezone('utc', CURRENT_TIMESTAMP)`) 때문에 `TIMESTAMP` 이며, `AttendanceDeadlineSchedulerLockTest` 가 서울/UTC 세션 사이에서 잠금이 지켜지는지 확인하고 `TIMESTAMPTZ` 로 바꾸면 실패함을 확인. ShedLock 은 만든 잠금 행을 기억하고 UPDATE 만 하므로 `shedlock` 행을 지우면 기억이 사라질 때까지 스케줄러가 건너뛰기만 함 → `DatabaseCleaner` 도 비우지 않음)
- [x] 조회 성능: N+1 해결, 인덱스, k6 부하 테스트 전후 비교 (#86: 조회 API 10개의 N+1 이 없음을 측정하고 `ReadApiQueryCountTest` 로 고정. `fine_ledger` 에 그룹 인덱스 2개를 추가하고 요약·원장 내역 쿼리를 고쳐 원장 53만 행에서 DB 실행 시간 8~23ms → 0.04~0.6ms, `docs/perf/fine-ledger-index.md`. #88: k6 로 같은 DB 에 변경 전후 앱을 띄워 비교, 변경 전은 초당 100~120요청 사이에서 DB CPU 한도에 닿고, 변경 후는 초당 약 1,600요청에서도 p95 2.9ms, `docs/perf/fine-ledger-load-test.md`. #93: 그룹 목록의 다음 회차 쿼리(#90)가 상관 서브쿼리를 시작 전 회차 행마다 돌려 그룹 50개에 약 5초(통계 표본에 따라 32ms, ANALYZE 15회 중 11회가 5초) → 그룹마다 LATERAL 로 1행만 찾게 바꿔 0.66ms, 15회 모두 같은 계획. 검토한 인덱스 `(group_id, status, meeting_at)` 는 이득이 작아 넣지 않음, `docs/perf/meetings-next-meeting.md`)
- [x] 실시간 상태: 폴링 → SSE 전환 (#98: 회차 상세를 반복 조회하지 않고 `GET /api/v1/meetings/{id}/events` 스트림으로 snapshot·참석 행·회차 상태·resync 를 받음. 브라우저 `EventSource` 가 헤더를 못 붙여 회차 하나에 묶인 15초 1회용 연결 토큰을 씀. 변경은 커밋 뒤(`AFTER_COMMIT`) 전용 스레드 큐에서 Redis pub/sub 로 모든 인스턴스에 보내고, 연결을 먼저 등록한 뒤 snapshot 을 읽어 사이 변경이 빠지지 않게 하며, 참석 행 `version` 으로 오래된 이벤트를 거름. 놓친 이벤트는 보관하지 않고 새 토큰으로 다시 연결해 맞춤. `MeetingEventStreamTest` 가 실제 HTTP 로 확인)
- [x] 스키마 관리: `ddl-auto` → Flyway 전환 (#67: `V1__init_schema.sql` 에 Hibernate 스키마와 부분 유니크 인덱스를 옮기고 `ddl-auto: validate`. 전후 `pg_dump --schema-only` 가 Flyway 기록 테이블 말고 같음을 확인. Hibernate create 스크립트는 `invite_codes.group_id` 유니크 제약 이름을 빠뜨려 직접 붙임)

### Phase 7. 배포
- [x] GitHub Actions CI (테스트 자동 실행) (#11: `.github/workflows/ci.yml`. `develop`·`main` 으로 가는 PR 과 두 브랜치 push 마다 `./gradlew check` 실행. Testcontainers 통합 테스트 포함, 서비스 클래스마다 라인 커버리지 80% 미만이면 실패(JaCoCo), 테스트·커버리지 리포트 7일 보관. 같은 PR 의 새 커밋은 이전 실행을 취소하고, push 는 커밋마다 검증)
- [x] Docker 이미지 빌드 (애플리케이션 `Dockerfile`, CI 에서 이미지 빌드) (#103: 멀티 스테이지 `Dockerfile`, JRE 17 에서 root 아닌 사용자로 실행, 기본 `prod` 프로필(`application-prod.yaml`, 접속 정보·비밀값 모두 환경 변수). Spring 이 `@ConfigurationProperties` 값의 풀리지 않은 `${...}` 를 글자 그대로 넣어 OAuth 값 4개가 빠져도 뜨는 것을 확인해, 진입점 `docker/entrypoint.sh` 가 필수 환경 변수를 먼저 확인. CI `image` job 이 PR·push 마다 빌드하고 `scripts/docker-smoke-test.sh` 로 PostgreSQL·Redis 와 함께 띄워 헬스 체크·`prod` 프로필·사용자·마이그레이션 개수와 버전·Redis 구독·운영 주기의 스케줄러 첫 실행·CORS·소셜 로그인 리다이렉트·ERROR 로그를 확인하고, yaml 에서 뽑은 필수 값을 하나씩 빼고 띄워 진입점이 막는지 확인. 기본 프로필 `local`, 프론트 주소 누락·고정값, root 실행, 카카오 인가 주소 변경, 진입점 목록 누락, 구독 채널 불일치로 바꾸면 모두 실패함을 확인. 레지스트리 push 는 배포 항목에서)
- [ ] AWS EC2 + RDS 배포, CD (서버 환경 변수에 장소 검색용 `OSM_CONTACT_EMAIL` 도 넣기, #91)
