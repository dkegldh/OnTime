# OnTime Backend

약속(친구 약속, 스터디, 정기 모임)에서 멤버의 출발/도착 상태를 공유하고,
약속 시간까지 도착하지 않은 멤버에게 미리 정한 벌금이나 벌칙을 자동으로 매기는 서비스의 백엔드입니다.

- 코드 규칙과 도메인 규칙: [`CLAUDE.md`](CLAUDE.md)
- 진행 상황: [`docs/ROADMAP.md`](docs/ROADMAP.md)

> 이 문서는 설계의 기준입니다. 기능을 추가하는 이슈마다 해당 범위의 ERD와 API 명세를 이 문서에 더합니다.
> 아직 구현 범위에 들어오지 않은 테이블은 해당 이슈에서 추가합니다.

## 기술 스택

Java 17, Spring Boot 4.1, Spring Data JPA (Hibernate 7), PostgreSQL 18, Redis 7.4,
JUnit 5, Testcontainers

## 실행

```bash
docker compose up -d   # PostgreSQL, Redis
./gradlew bootRun      # profile: local
./gradlew test         # Docker 필요 (Testcontainers)
```

Swagger: http://localhost:8080/swagger-ui.html

### Docker 이미지

```bash
docker build -t ontime-backend:local .
scripts/docker-smoke-test.sh ontime-backend:local   # PostgreSQL·Redis 와 함께 띄워 헬스 체크까지 확인
```

- `Dockerfile` 은 멀티 스테이지입니다. JDK 17 에서 `bootJar` 를 만들고, JRE 17 이미지에서 root 가 아닌 사용자로 실행합니다. jar 를 레이어(의존성, 로더, 애플리케이션)로 풀어 코드만 바뀌면 작은 레이어만 새로 만듭니다.
- 이미지 빌드는 테스트를 돌리지 않습니다. 테스트는 CI 의 `test` job(`./gradlew check`)이 맡습니다.
- 이미지의 기본 프로필은 `prod` (`application-prod.yaml`) 입니다. 접속 정보와 비밀값은 모두 실행할 때 환경 변수로 줍니다.
- 필수 값이 없거나 비어 있으면 진입점(`docker/entrypoint.sh`)이 java 를 띄우기 전에 막습니다.
  - Spring Boot 는 `@ConfigurationProperties` 로 묶는 값의 `${...}` 를 풀지 못하면 실패하지 않고 글자 그대로 넣습니다. 확인해 보니 OAuth 클라이언트 값 4개는 빠져도 애플리케이션이 떴고(`"${GOOGLE_CLIENT_ID}"` 가 클라이언트 id 가 됨), 로그인할 때에야 드러났습니다. DB 접속 정보와 JWT 키는 글자 그대로의 값이 잘못된 값이라 우연히 실패했습니다.
  - 기본값 없이 `${VAR}` 를 새로 쓰면 진입점의 `REQUIRED_ENV` 에도 넣습니다. 빠뜨리면 실행 확인 스크립트가 실패합니다.
- CI 의 `image` job 이 PR 과 `develop`·`main` push 마다 이미지를 빌드하고 `scripts/docker-smoke-test.sh` 로 확인합니다(#103). 레지스트리에는 아직 올리지 않습니다.
  - 정상 실행: 헬스 체크 `{"status":"ok"}`, `prod` 프로필, root 가 아닌 사용자, 저장소의 마이그레이션이 모두 적용됨(개수·마지막 버전, 실패 기록 없음), Redis 채널 `meeting-events` 구독, 운영 주기 그대로 스케줄러 첫 실행(`shedlock` 행, 다음 분 0초까지 기다림), CORS 가 `FRONTEND_URL` 만 허용, 구글·카카오 인가 요청이 각 제공자로 리다이렉트, 로그에 `ERROR` 없음. 헬스 체크는 DB·Redis 를 보지 않으므로 이 항목들을 따로 확인합니다.
  - 필수 값 누락: `application.yaml`·`application-prod.yaml` 에서 기본값 없이 쓰는 `${VAR}` 를 뽑아 진입점 목록과 같은지 보고, 하나씩 빼고 띄워 진입점이 막는지 봅니다.

| 환경 변수 | 필수 | 설명 |
| --- | --- | --- |
| `DB_URL` | 예 | 예: `jdbc:postgresql://<호스트>:5432/ontime` |
| `DB_USERNAME`, `DB_PASSWORD` | 예 | DB 계정 |
| `REDIS_HOST` | 예 | Redis 호스트 |
| `REDIS_PORT` | 아니오 | 기본 `6379` |
| `REDIS_PASSWORD` | 아니오 | 비어 있으면 인증 없이 접속 |
| `FRONTEND_URL` | 예 | CORS 허용 출처이자 소셜 로그인 뒤 돌아갈 프론트 주소. 예: `https://app.example.com` |
| `JWT_SECRET_KEY` | 예 | HS256 서명 키, UTF-8 32바이트 이상 |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | 예 | 구글 소셜 로그인 |
| `KAKAO_CLIENT_ID`, `KAKAO_CLIENT_SECRET` | 예 | 카카오 소셜 로그인 |
| `OSM_CONTACT_EMAIL` | 아니오 | 장소 검색(Nominatim) 연락 메일. 비어 있으면 보내지 않음 |
| `JAVA_TOOL_OPTIONS` | 아니오 | JVM 옵션. 기본 `-XX:MaxRAMPercentage=75` (컨테이너 메모리 한도 기준 힙) |

- 소셜 로그인 제공자 등록(구글, 카카오)은 `application.yaml` 에 있어 모든 프로필이 같이 씁니다.
- 운영 리프레시 쿠키는 `Secure` 입니다(`jwt.refresh-cookie-secure` 기본 `true`). https 와 도메인, 프록시 헤더(`X-Forwarded-*`) 처리는 배포 항목에서 정합니다.

### 스키마 관리 (Flyway)

- 스키마는 Flyway 마이그레이션(`src/main/resources/db/migration/V{n}__설명.sql`)이 애플리케이션 시작 때 만듭니다. Hibernate 는 `ddl-auto: validate` 로 엔티티와 테이블·컬럼·타입이 맞는지만 확인하고, 어긋나면 애플리케이션이 뜨지 않습니다. (제약·인덱스는 확인하지 않음)
- 스키마를 바꿀 때는 새 마이그레이션 파일을 추가합니다. 이미 적용된 파일을 고치면 체크섬이 달라져 Flyway 가 시작을 거부합니다.
- 제약·인덱스·NOT NULL·기본값·컬럼 길이·시퀀스 옵션과 테이블 밖의 객체(뷰, 트리거, 함수, ENUM·도메인 타입, 확장, 스키마)는 `SchemaContractTest` (#69) 가 확인합니다. Flyway 로 만든 DB의 PostgreSQL 카탈로그(`pg_attribute`, `pg_constraint`, `pg_indexes`, `pg_sequences` 등)를 한 줄씩 뽑아 기준 파일 `src/test/resources/schema/expected-schema.txt` 와 줄 단위로 비교합니다. 새 마이그레이션을 추가하면 테스트가 실패하므로, 테스트가 실제 스키마를 써 두는 `build/schema-contract/actual-schema.txt` 에서 바뀐 줄이 의도와 같은지 확인하고 기준 파일 본문을 그 내용으로 바꿉니다. 스키마 변경이 PR diff 에 기준 파일의 줄 변화로 드러납니다.
- `V1__init_schema.sql` 은 Flyway 전환(#67) 전 Hibernate `ddl-auto` 가 만들던 스키마와 부분 유니크 인덱스를 그대로 옮긴 것입니다. 두 방식으로 만든 DB의 `pg_dump --schema-only` 가 Flyway 기록 테이블 말고는 같은 것을 확인했습니다.
- Flyway 전환 전에 만든 로컬 DB는 테이블은 있지만 Flyway 기록이 없어 애플리케이션이 뜨지 않습니다. 한 번 초기화합니다(로컬 데이터는 지워짐).

  ```bash
  docker compose down -v && docker compose up -d
  ```

## ERD

시각은 `TIMESTAMPTZ`(UTC 저장)입니다. (예외: ShedLock 전용 `shedlock` 테이블은 `TIMESTAMP`. 아래 "지각/결석 스케줄러" 참고) 날짜(`DATE`)와 만나는 시각(`TIME`)은 KST 기준 값입니다.
enum은 `VARCHAR` + `CHECK` 제약으로 저장합니다.

```mermaid
erDiagram
    users ||--o{ social_accounts : "소셜 로그인"
    users ||--o{ group_members : "참여"
    meeting_groups ||--o{ group_members : "멤버"
    meeting_groups ||--o| invite_codes : "초대"
    meeting_groups ||--o{ meetings : "회차"
    meetings ||--o{ attendances : "참석"
    users ||--o{ attendances : "참석"
    meeting_groups ||--o{ fine_ledger : "원장"
    meetings ||--o{ fine_ledger : "부과"
    attendances ||--o{ fine_ledger : "원장 (CHARGE는 0..1)"
    users ||--o{ fine_ledger : "벌금"
    attendances ||--o{ excuse_requests : "빠지기 신청 (PENDING은 0..1)"

    users {
        BIGINT id PK
        VARCHAR nickname
        VARCHAR profile_image_url
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    social_accounts {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR provider "GOOGLE | KAKAO"
        VARCHAR provider_user_id "구글 sub, 카카오 id"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    meeting_groups {
        BIGINT id PK
        VARCHAR name "최대 30자"
        VARCHAR type "ONE_TIME | RECURRING"
        VARCHAR place_name "최대 50자"
        DOUBLE latitude
        DOUBLE longitude
        DATE start_date "일회성: 약속 날짜, 정기: 기간 시작일 (KST)"
        DATE end_date "정기: 기간 종료일 (KST, 포함), 일회성 null"
        INT days_of_week "정기: 요일 비트마스크 1~127, 일회성 null"
        TIME meeting_time "만나는 시각 (KST)"
        INT grace_minutes "유예시간"
        INT absent_after_minutes "결석 판정"
        INT arrival_radius_m "도착 인정 반경"
        VARCHAR fine_type "MONEY | TEXT"
        BIGINT fine_amount "원, TEXT면 0"
        VARCHAR penalty_text "TEXT일 때만"
        TIMESTAMPTZ deleted_at "soft delete"
        BIGINT version "낙관적 락"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    group_members {
        BIGINT id PK
        BIGINT group_id FK
        BIGINT user_id FK
        VARCHAR role "OWNER | MEMBER"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    invite_codes {
        BIGINT id PK
        BIGINT group_id FK "유니크, 그룹당 1개"
        VARCHAR code "8자, 유니크"
        TIMESTAMPTZ expires_at
        BIGINT version "낙관적 락"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    meetings {
        BIGINT id PK
        BIGINT group_id FK
        TIMESTAMPTZ meeting_at "약속 일시"
        VARCHAR status "SCHEDULED | ONGOING | CLOSED"
        VARCHAR place_name "스냅샷"
        DOUBLE latitude "스냅샷"
        DOUBLE longitude "스냅샷"
        INT grace_minutes "스냅샷"
        INT absent_after_minutes "스냅샷"
        INT arrival_radius_m "스냅샷"
        VARCHAR fine_type "스냅샷"
        BIGINT fine_amount "스냅샷"
        VARCHAR penalty_text "스냅샷"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    attendances {
        BIGINT id PK
        BIGINT meeting_id FK
        BIGINT user_id FK
        VARCHAR status "READY | MOVING | ARRIVED | LATE | LATE_ARRIVED | ABSENT | EXCUSED"
        TIMESTAMPTZ departed_at
        TIMESTAMPTZ arrived_at
        BIGINT version "낙관적 락"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    fine_ledger {
        BIGINT id PK
        BIGINT group_id FK
        BIGINT meeting_id FK "CHARGE면 필수, WAIVE는 CHARGE에서 복사"
        BIGINT attendance_id FK "CHARGE면 필수, WAIVE는 CHARGE에서 복사"
        BIGINT user_id FK
        VARCHAR type "CHARGE | WAIVE | PAYMENT"
        VARCHAR reason "LATE | ABSENT, CHARGE일 때만"
        BIGINT amount "원, 0 이상 (TEXT 그룹은 0, PAYMENT는 1 이상)"
        BIGINT ref_ledger_id FK "WAIVE가 면제하는 CHARGE, WAIVE일 때만"
        TIMESTAMPTZ created_at "부과·면제·납부를 기록한 서버 시각"
    }
    excuse_requests {
        BIGINT id PK
        BIGINT attendance_id FK "ON DELETE CASCADE"
        VARCHAR status "PENDING | APPROVED | REJECTED | CANCELED"
        VARCHAR reason "선택, 최대 100자"
        TIMESTAMPTZ decided_at "승인·거절·취소한 서버 시각"
        BIGINT version "낙관적 락"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
```

### users, social_accounts

- 소셜 로그인(구글, 카카오)으로 가입합니다. 처음 보는 소셜 계정이면 사용자와 소셜 계정을 같은 트랜잭션에서 만들고, 다시 로그인하면 `(provider, provider_user_id)` 로 같은 사용자를 찾습니다.
- `(provider, provider_user_id)` 유니크(`uk_social_accounts_provider_user`). 같은 계정의 첫 로그인이 동시에 와도 사용자는 하나만 생깁니다. 진 쪽은 자기 가입(사용자 행 포함)을 롤백하고, 이긴 쪽이 만든 사용자로 로그인합니다(`newUser = false`).
- `user_id` 인덱스. 계정 연동은 하지 않으므로 구글과 카카오로 각각 로그인하면 다른 사용자입니다.
- `nickname`(최대 20자), `profile_image_url`(최대 255자)은 첫 로그인 때 제공자 값을 **초깃값**으로 저장합니다. 다시 로그인해도 덮어쓰지 않습니다(사용자가 바꾼 값 보존). 닉네임 변경은 `PATCH /api/v1/users/me` 에서 다룹니다.
  - 닉네임: 저장할 수 없는 문자(제어 문자, 짝이 맞지 않는 서로게이트)를 지우고, 앞뒤의 공백과 보이지 않는 문자(NBSP, BOM, 폭 없는 공백, 한글 채움 문자)를 지운 뒤 20자(코드 포인트 기준, 이모지가 반으로 갈리지 않음)로 자릅니다. 결과가 없거나 비었거나 보이지 않는 문자(공백, NBSP, 폭 없는 문자, 한글 채움 문자)뿐이면 `사용자`.
    - 초깃값이라 거절하지 않고 정리합니다. 거절하면 제공자 닉네임이 그대로인 한 그 계정은 계속 가입할 수 없습니다(NUL 은 PostgreSQL 에 저장할 수 없어 가입 트랜잭션이 실패).
    - 자른 끝의 공백과 보이지 않는 문자도 지웁니다. 가운데의 보이지 않는 문자, 태그 문자(U+E0000~U+E007F, 깃발 이모지의 끝부분), 숫자 앞에 붙는 기호(U+0600 등)는 그대로 둡니다.
    - 문자 판정 기준은 닉네임 변경(`PATCH /api/v1/users/me`)과 같습니다(`NicknameCharacters`). 변경은 같은 값을 정리하지 않고 거절합니다.
  - 프로필 이미지: 없거나 255자를 넘으면 null (잘린 URL은 쓸 수 없으므로 자르지 않음).
- 제공자 응답에서 쓰는 값: 구글(userinfo, scope `profile`) `sub`, `name`, `picture` / 카카오(`/v2/user/me`) `id`, `kakao_account.profile.nickname`, `kakao_account.profile.profile_image_url`. 식별자가 없으면 로그인 실패입니다. 이메일은 받지 않습니다(구글 scope에 `openid` 를 넣으면 OIDC 경로로 바뀌어 카카오와 처리가 갈라지므로 넣지 않음).

### meeting_groups

| 컬럼 | 규칙 |
| --- | --- |
| `type` | `ONE_TIME`(일회성 약속, 회차 1개) 또는 `RECURRING`(정기 모임, 기간 안의 고른 요일마다 회차). |
| `start_date` + `meeting_time` | 일회성: KST 기준 약속 일시. 생성할 때 서버 시각보다 뒤여야 합니다. 정기: 기간 시작일과 매 회차의 만나는 시각. 시작일은 오늘(KST) 이후여야 합니다(오늘 포함). |
| `end_date` | 정기 모임 기간 종료일(KST, 포함). 시작일 이후이고, 기간은 시작일·종료일 포함 최대 90일입니다. 일회성은 null. |
| `days_of_week` | 정기 모임 요일. 비트마스크로 저장합니다: 월=1, 화=2, 수=4, 목=8, 금=16, 토=32, 일=64 (예: 월·수 = 5). 1~127. 일회성은 null. |
| CHECK `chk_meeting_groups_schedule` | 일회성은 `end_date`, `days_of_week` 가 모두 null, 정기는 모두 있고(NOT NULL을 따로 검사: `between` 은 NULL이면 CHECK를 통과시킴) `end_date >= start_date`, `days_of_week` 1~127. |
| `grace_minutes` | 0~60분 |
| `absent_after_minutes` | 1~180분, `grace_minutes` 보다 커야 합니다. |
| `arrival_radius_m` | 50~1000m |
| `fine_type`, `fine_amount`, `penalty_text` | `MONEY` 면 `fine_amount` 1~1,000,000원 필수, `penalty_text` 는 저장하지 않습니다. `TEXT` 면 `penalty_text` 필수(최대 100자), `fine_amount = 0` 입니다. |
| `version` | `@Version` 낙관적 락. 수정(이름·규칙)과 삭제, 또는 두 수정이 동시에 커밋되면 나중 쪽이 `409 CONCURRENT_UPDATE` 로 실패하고, 그 요청의 회차 스냅샷 변경도 같이 롤백됩니다. (없으면 수정 쪽 UPDATE가 `deleted_at` 이나 앞선 수정을 되돌릴 수 있음) |
| `deleted_at` | 삭제는 soft delete 입니다. 이후 벌금 원장(append-only)이 그룹을 참조하므로 행을 지우지 않습니다. 삭제된 그룹은 모든 조회에서 없는 그룹으로 취급합니다. 진행 중인 회차(`meetings` 참고)가 있으면 삭제를 `409 GROUP_HAS_ONGOING_MEETING` 으로 거절합니다. |

### group_members

- `(group_id, user_id)` 유니크
- `(user_id, group_id)` 인덱스: 내 그룹 목록 조회용
- 그룹을 만든 사용자가 `OWNER` 로 등록됩니다. 초대 코드로 참여한 사용자는 `MEMBER` 입니다.
- 같은 사용자가 동시에 참여를 요청해도 `(group_id, user_id)` 유니크 제약이 중복 행을 막고, 그 위반은 `409 ALREADY_MEMBER` 로 응답합니다.
- 나가기는 행을 지웁니다(다시 참여 가능). 참석 기록과 벌금 원장은 멤버 행이 아니라 사용자와 회차를 참조하므로 이미 시작한 회차의 이력은 남습니다. (아직 시작하지 않은 회차의 참석 행은 지웁니다. `attendances` 참고)
- 방장은 나갈 수 없습니다. (방장 위임은 로드맵에 없음)

### invite_codes

- 그룹당 하나(`group_id` 유니크), `code` 유니크
- 코드: 8자, 헷갈리는 문자(0, O, 1, I, L)를 뺀 대문자와 숫자 31종, `SecureRandom`
- 유효기간 7일. 만료 시각 정각부터 쓸 수 없습니다.
- 다시 발급하면 같은 행의 `code` 와 `expires_at` 을 바꿉니다. 이전 코드는 바로 무효가 됩니다.
- `version`: 동시에 재발급하면 나중 쪽이 `409 CONCURRENT_UPDATE` 로 실패합니다. (받은 코드가 이미 무효인 상황 방지)
- 같은 그룹의 첫 발급이 동시에 오거나, 다른 그룹과 동시에 같은 코드를 만들면 유니크 제약이 막고 `409 CONCURRENT_UPDATE` 로 응답합니다.

### meetings

- 약속 한 번(회차)입니다. 그룹을 생성할 때 같은 트랜잭션에서 회차를 만들고, 방장을 모든 회차에 `READY` 로 등록합니다.
  - 일회성: 회차 1개. `meeting_at` 은 그룹의 `start_date` + `meeting_time` (KST)을 UTC 시각으로 바꾼 값입니다.
  - 정기: `start_date` ~ `end_date` 안에서 요일이 `days_of_week` 에 든 날짜마다 `날짜 + meeting_time` (KST) 회차 1개. 요일은 KST 날짜로 판단합니다. 서버 시각과 같거나 앞선 회차(오늘이 고른 요일인데 시각이 이미 지남)는 만들지 않고, 만들 회차가 하나도 없으면 `NO_MEETING_IN_PERIOD` 로 거절합니다. 최대 90회차입니다.
- `meeting_at` 은 지각 판정의 기준입니다.
- 장소, 유예/결석/반경, 벌금 규칙은 그룹 값을 **복사**해 둡니다(스냅샷). 지각 판정, 도착 반경, 부과 금액, 벌금 요약의 TEXT 판단은 모두 회차 스냅샷 기준입니다.
  - 그룹 규칙 수정(#57)은 **시작 전 회차**(아래 정의)의 스냅샷에만 복사합니다. 경계는 약속 시각 정각이고(정각부터는 시작한 회차라 바꾸지 않음), 판정은 수정 요청의 서버 시각 하나로 합니다. 이미 시작한 회차(진행 중, `CLOSED`)는 지각 판정과 부과 금액이 바뀌지 않도록 그대로 둡니다.
  - 반영은 회차를 읽어 고치지 않고 조건부 벌크 UPDATE(`WHERE status = 'SCHEDULED' AND meeting_at > :now`)로 합니다. 스케줄러가 회차 행을 잠그고 `ONGOING` 으로 바꾸는 중이면 UPDATE 는 그 커밋을 기다렸다가 커밋된 행으로 조건을 다시 확인하므로(PostgreSQL READ COMMITTED), 그 사이 시작한 회차는 바뀌지 않습니다. 반대로 수정이 먼저 커밋되면 스케줄러는 바뀐 규칙으로 처리합니다(약속 시각 전에 판정해 허용된 수정).
  - **출발 버튼이 열린 회차**(약속 3시간 전부터)도 시작 전이면 반영합니다. 이미 출발(`MOVING`)한 멤버도 도착은 바뀐 장소·반경으로 판정하므로, 프론트는 회차 상세를 다시 받아 장소를 보여줘야 합니다.
- `status`: 만들 때는 `SCHEDULED` 입니다. 지각/결석 스케줄러가 약속 시각 정각부터 `ONGOING`, 결석 시각(약속시간 + `absent_after_minutes`) 정각부터 `CLOSED` 로 바꿉니다. 그 밖의 전이는 없습니다(`INVALID_STATE`). 아래 "지각/결석 스케줄러" 참고.
- **시작 전 회차**: `status = SCHEDULED` 이고 `meeting_at` 이 서버 시각보다 뒤인 회차. 약속 시각 정각부터는 시작한 회차입니다.
- **진행 중인 회차**: 시작했고 아직 `CLOSED` 가 아닌 회차. `status = ONGOING` 이거나, `status = SCHEDULED` 이고 `meeting_at <= 서버 시각` 인 회차(스케줄러가 아직 시작 처리하지 않음)입니다. 결석 시각이 지나도 스케줄러가 벌금을 부과하고 `CLOSED` 로 바꾸기 전까지는 진행 중입니다.
  - 그룹 삭제는 진행 중인 회차가 있으면 거절합니다(#36). 삭제된 그룹의 회차는 스케줄러가 처리하지 않으므로, 약속 도중에 지우면 확정 전 결석 벌금을 피할 수 있기 때문입니다.
  - 시작 처리 전의 `SCHEDULED` 회차도 약속 시각으로 판단하므로, 삭제 판정은 스케줄러의 진행 여부에 좌우되지 않고 스케줄러가 쥔 회차 잠금을 기다리지도 않습니다. (스케줄러가 시작 처리를 커밋하기 전이어도 거절)
  - 판정은 삭제 요청의 서버 시각 하나로 합니다. 약속 시각 전에 판정해 허용된 삭제는 시작 전 취소로 보고, 커밋까지 사이에 약속 시각이 지나도 되돌리지 않습니다. 이 사이는 `deleted_at` UPDATE가 그룹 행 잠금(면제·납부의 `FOR NO KEY UPDATE` 등)을 기다리는 시간만큼 길어질 수 있습니다. 그동안 스케줄러가 회차를 `ONGOING` 으로 바꾸면(삭제가 커밋 전이라 `deleted_at` 이 null로 보임), 삭제가 커밋된 뒤 그 회차는 `ONGOING` 으로 남고 더는 처리되지 않습니다. 결과는 시작 전 취소와 같습니다.
- `(group_id, id)` 인덱스: 그룹의 회차 목록 조회용
- `(status, meeting_at)` 인덱스: 스케줄러의 처리 대상 회차 조회용
- 그룹을 삭제(soft delete)해도 회차 행은 남지만, 조회에서는 없는 회차로 취급합니다.

### attendances

- 회차별 멤버 참석 상태. `(meeting_id, user_id)` 유니크
- 생성: 그룹을 만들면 방장, 초대 코드로 참여하면 그 멤버를 **시작 전 회차**에 `READY` 로 등록합니다. 이미 시작한 회차에는 등록하지 않습니다.
- 나가기: **시작 전 회차**의 참석 행을 지웁니다. 남겨 두면 나간 멤버가 상세에 `READY` 로 보이고, 이후 지각 스케줄러가 벌금을 매기게 됩니다. 이미 시작한 회차의 기록은 남습니다.
- `version`: 도착 버튼과 지각 스케줄러가 같은 행을 동시에 바꿀 수 있어 낙관적 락을 씁니다. 출발/도착이 충돌하면 서버가 새 트랜잭션으로 한 번 다시 판정합니다(`AttendanceButtonService`). 충돌한 시도는 아무것도 저장되지 않았으므로 중복 반영이 없고, 결과는 그 시점에 처음 누른 것과 같습니다. 다시 판정도 충돌하면 `409 CONCURRENT_UPDATE` 입니다.
- 출발: `READY → MOVING`, `departed_at` 에 서버 시각을 기록합니다. 약속 3시간 전 정각부터, 약속시간 + 유예 정각 전까지 누를 수 있습니다. 유예가 지난 READY는 지각 스케줄러가 LATE로 바꿀 대상이므로, 스케줄러가 아직 돌지 않았어도 서버 시각만으로 거절합니다.
- 도착: 요청 위치와 회차 장소(스냅샷)의 거리를 하버사인 공식(지구 반지름 6,371km)으로 계산해 `arrival_radius_m` 이내(같은 거리 포함)일 때만 인정하고, `arrived_at` 에 서버 시각을 기록합니다. 약속 3시간 전 정각부터 누를 수 있습니다. 반경 밖이면 `400 ARRIVE_TOO_FAR` 이고, `message` 에 거리와 반경을 넣습니다(예: "약속 장소에서 320m 떨어져 있어요. 100m 안에서 눌러 주세요."). 거리는 GPS 오차를 고려해 1km 미만은 10m 단위, 1km 이상은 0.1km 단위(`1.2km`)로 **올림**합니다. 반올림하면 반경 200m 에서 201m 인 사용자에게 "200m 떨어져 있어요"처럼 반경 안처럼 보이는 거리가 나올 수 있어서입니다.
  - `READY/MOVING` 이고 약속시간 + 유예 정각 전이면 `ARRIVED`
  - `LATE` 이거나, 약속시간 + 유예 정각이 지난 `READY/MOVING` 이면 `LATE_ARRIVED`. 지각 판정은 서버 시각 기준이라, 지각 스케줄러가 아직 돌지 않아 READY/MOVING으로 남아 있어도 LATE로 보고 `LATE → LATE_ARRIVED` 로 판정합니다. (스케줄러가 먼저 돈 경우와 최종 상태는 같고, 중간 LATE는 저장하지 않습니다)
  - 그래서 스케줄러보다 먼저 도착한 지각자는 LATE를 거치지 않습니다. 벌금은 상태를 바꾸는 순간이 아니라 결과가 확정된 행을 보고 매깁니다. (아래 "지각/결석 벌금" 참고)
  - 약속시간 + `absent_after_minutes` 정각부터는 스케줄러가 ABSENT로 바꿀 대상이라 상태와 관계없이 거절합니다.
- 서버 시각은 마이크로초 단위로 내림해 씁니다(`ClockConfig`). PostgreSQL `TIMESTAMPTZ` 가 마이크로초 아래를 반올림하므로, 자르지 않으면 유예 끝 0.5µs 안쪽 도착이 `ARRIVED` 로 판정되고 `arrived_at` 은 유예 끝 정각으로 저장될 수 있습니다.
- 상태 전이 검사는 `Attendance` 엔티티의 메서드에 있습니다. 허용되지 않은 전이는 `409 INVALID_STATE` 입니다.
- 지각/결석은 스케줄러가 바꿉니다. 출발/도착 시각은 바꾸지 않습니다(MOVING이었다면 `departed_at` 이 남음).
  - 약속시간 + 유예 정각부터 `READY/MOVING → LATE`
  - 약속시간 + `absent_after_minutes` 정각부터 `LATE → ABSENT`. `READY/MOVING` 은 한 번의 실행에서 LATE를 거쳐 ABSENT가 됩니다(중간 LATE는 같은 트랜잭션 안이라 저장되지 않음).
  - 이미 끝난 상태(`ARRIVED`, `LATE_ARRIVED`, `ABSENT`, `EXCUSED`)는 바꾸지 않습니다.
- 지각/결석 벌금은 결과가 확정된 행에 스케줄러가 부과합니다. 아래 `fine_ledger` 참고.

### excuse_requests

- 미리 빠지기 신청입니다. 멤버가 신청하고 방장이 승인하면 참석 행이 `READY → EXCUSED` 가 됩니다. 빠진 행은 지각/결석 판정과 벌금 부과에서 빠집니다(스케줄러는 `EXCUSED` 를 바꾸지 않음).
- **빠지기 마감** = 약속 시각 − 24시간(회차의 `meeting_at` 기준). 마감 **정각부터** 신청·승인·거절·취소를 모두 `409 EXCUSE_DEADLINE_PASSED` 로 거절합니다(`!now.isBefore(마감)`, 다른 경계와 같은 규칙).
  - 마감 계산은 `Meeting.isExcuseClosedAt(now)` 한 곳에 있습니다. 조회 쿼리는 같은 경계를 `meeting_at <= now + 24h` 로 바꿔 쓰며, 이 값은 `Meeting.excuseClosedMeetingAtOrBefore(now)` 로 계산해 파라미터로 넘깁니다(규칙이 SQL에 따로 생기지 않게).
- `status`
  - `PENDING`: **방장이 처리하지 않은 신청**입니다. "아직 승인할 수 있음"이라는 뜻이 아닙니다.
  - `APPROVED`, `REJECTED`, `CANCELED`(신청자 취소): 처리된 신청. `decided_at` 에 처리한 서버 시각을 기록합니다.
  - **만료는 저장하지 않습니다.** `PENDING` 이고 서버 시각이 마감 이후면 응답에서 `EXPIRED` 로 보여줍니다. 스케줄러로 저장해도 실행 간격(1분)만큼의 틈은 남아 시각 검사가 어차피 필요하고, 경계에서 승인·취소와 스케줄러가 부딪히는 경우만 늘기 때문입니다. (저장된 상태 + 서버 시각으로 지금 상태를 판정하는 것은 도착의 지각 판정, "시작 전 회차"와 같은 방식)
- 승인은 신청 `PENDING → APPROVED` 와 참석 `READY → EXCUSED` 를 한 트랜잭션에서 바꿉니다. 참석 전이 검사는 `Attendance.excuse(now)` 에 있습니다. 방장은 자기 신청도 승인할 수 있습니다.
- 승인된 신청은 취소할 수 없습니다. (빠지기 철회는 범위 밖)
- 부분 유니크 인덱스 `uk_excuse_requests_pending_attendance` = `(attendance_id) WHERE status = 'PENDING'`: 참석 행당 대기 신청은 하나입니다. 거절·취소된 신청은 남기고 다시 신청할 수 있습니다. 같은 참석 행의 신청이 동시에 와도 하나만 저장되고, 나머지는 `409 EXCUSE_ALREADY_REQUESTED` 입니다. (`db/migration/V1__init_schema.sql`)
- CHECK `chk_excuse_requests_decided`: `PENDING` 이면 `decided_at` 이 없고, 처리된 신청이면 있습니다.
- `attendance_id` FK `fk_excuse_requests_attendance` 는 `ON DELETE CASCADE` 입니다. 그룹을 나가 시작 전 회차의 참석 행을 지우면(벌크 삭제라 JPA cascade가 동작하지 않음) 신청도 DB가 함께 지웁니다.
  - 신청 검사 뒤 나가기가 먼저 커밋되면 신청 저장이 FK 위반으로 실패하고 `403 NOT_GROUP_MEMBER` 로 응답합니다. 신청이 먼저 커밋되면 나가기가 기다렸다가 신청까지 지웁니다.
- `version`: 승인·거절·취소가 동시에 커밋되면 나중 쪽이 `409 CONCURRENT_UPDATE` 로 실패합니다. 신청 상태와 참석 상태는 항상 맞습니다(`APPROVED`+`EXCUSED` 또는 `CANCELED`/`REJECTED`+`READY`).

### 지각/결석 스케줄러

- 매분 0초에 돕니다(`AttendanceDeadlineScheduler`). 한 번의 실행은 시작할 때 구한 서버 시각 하나로 모든 회차를 판정합니다.
- 처리 대상: `SCHEDULED` 또는 `ONGOING` 이고 `meeting_at <= 서버 시각`(약속 시각 정각 포함)인 회차. 삭제된 그룹의 회차는 처리하지 않습니다(대상을 고른 뒤 삭제된 경우도 처리할 때 다시 확인). 낙관적 락 충돌은 예상된 실패라 INFO 한 줄, 그 밖의 실패는 WARN과 스택 트레이스로 남깁니다.
- 회차마다 트랜잭션을 나눕니다. 한 회차에서 실패해도(낙관적 락 충돌 등) 그 회차만 롤백되고 다른 회차는 처리합니다. 실패한 회차는 상태가 그대로라 다음 실행에서 다시 처리됩니다.
- 한 회차의 처리 순서: `SCHEDULED` 면 `ONGOING` → `READY/MOVING/LATE` 행에 지각/결석 적용 → 확정 행(`LATE_ARRIVED`, `ABSENT`)에 벌금 부과 → 결석 시각 정각부터는 `CLOSED`. 서버가 멈춰 있다 결석 시각 뒤에 처음 돌아도 한 번에 `SCHEDULED → ONGOING → CLOSED` 까지 처리합니다.
- 부과와 회차 종료가 같은 트랜잭션이므로 `CLOSED` 회차의 확정 행은 항상 부과되어 있습니다. 부과가 실패하면 그 회차의 전이도 함께 롤백되고 다음 실행에서 다시 처리됩니다.
- 참석 행은 한 번에 읽고 전이·확정 판정을 메모리에서 합니다. 전이 뒤에 참석 행을 다시 조회하면 AUTO flush로 UPDATE가 트랜잭션 중간에 나가 행 잠금을 커밋까지 쥐게 되고, 그동안 같은 행의 도착 요청이 기다리기 때문입니다.
- 동시성: 출발/도착 버튼과 스케줄러가 같은 참석 행을 바꾸면 `@Version` 으로 나중 커밋이 실패합니다. 버튼 쪽은 서버가 한 번 다시 판정하고(위 "참석" 참고), 스케줄러 쪽은 그 회차를 롤백하고 다음 실행에서 다시 처리합니다. 유예 뒤 도착이면 어느 쪽이 먼저든 최종 상태는 `LATE_ARRIVED` 로 같습니다. 경계에서 버튼이 지면(결석 시각 직전 도착이 ABSENT 커밋에 짐, 유예 끝 직전 출발이 LATE 커밋에 짐) 경계 뒤에 누른 것과 같은 `409 INVALID_STATE` 입니다. 처음 누른 시각으로 되돌리지 않습니다(판정은 처리 시점의 서버 시각 기준). 여러 인스턴스가 동시에 돌아도 회차 행을 비관적 락(`SELECT ... FOR UPDATE`)으로 읽어 같은 회차의 처리는 하나씩 진행되므로, 같은 결과이고 참석 행은 한 번만 바뀝니다. (잠그지 않으면 이전 시각을 든 인스턴스가 닫힌 회차를 `ONGOING` 으로 덮어쓸 수 있음. `meetings` 에는 `@Version` 이 없음)
- 다중 인스턴스(#71): ShedLock 잠금(`attendanceDeadlineScheduler`)을 얻은 인스턴스 하나만 그 분의 실행을 하고, 나머지는 기다리지 않고 건너뜁니다. 잠금은 중복 실행을 줄이는 앞단 방어이고, 정합성은 위의 DB 방어(회차 행 비관적 락, 참석 행 `@Version`, 원장 부분 유니크 인덱스)가 지킵니다. 잠금 없이 실행이 겹쳐도 결과는 같습니다.
  - 잠금은 `shedlock` 테이블(V2 마이그레이션)에 두고, 만료 판단은 인스턴스마다 다를 수 있는 서버 시계 대신 DB 시계로 합니다(`usingDbTime`). 판정 시각은 지금처럼 앱의 `Clock` 입니다.
  - `lockAtMostFor = 55s`: 잠금을 쥔 인스턴스가 죽어도 다음 분의 실행은 막지 않습니다. `lockAtLeastFor = 30s`: 실행이 일찍 끝나도 30초는 잠금을 쥐어, 시계가 조금 늦은 인스턴스가 같은 분의 실행을 다시 하지 않게 합니다.
  - `shedlock` 의 시각 컬럼은 `TIMESTAMPTZ` 가 아니라 `TIMESTAMP` 입니다. ShedLock 이 PostgreSQL 에서 `timezone('utc', CURRENT_TIMESTAMP)`(time zone 없는 UTC 값)로 쓰고 비교하므로, `TIMESTAMPTZ` 면 세션 time zone 이 다른 인스턴스 사이에서 잠금 만료가 어긋납니다.
  - **`shedlock` 행을 지우지 않습니다.** ShedLock 은 한 번 만든 잠금 행을 메모리에 기억하고 UPDATE 만 하므로, 지우면 그 기억이 GC 로 사라지거나 재시작할 때까지 스케줄러가 조용히 건너뛰기만 합니다(언제 회복될지 보장할 수 없음). 잠금을 풀어야 하면 `lock_until` 을 과거로 UPDATE 합니다.
  - `LockAssert.assertLocked()` 는 쓰지 않습니다. 잠금 설정이 빠졌을 때 지각/결석 처리를 멈추게 하기보다, DB 방어로 계속 처리하는 쪽이 낫기 때문입니다. 잠금이 걸리는지는 `AttendanceDeadlineSchedulerLockTest` 가 확인합니다.
- `ontime.scheduler.enabled=false` 면 스케줄러를 등록하지 않습니다. 통합 테스트는 `src/test/resources/config/application.yaml` 로 끄고, 처리 메서드를 직접 호출합니다. 실행 주기는 `ontime.scheduler.cron`(기본 `0 * * * * *`, 기본값은 코드 한 곳에만 두고 설정 파일에는 적지 않음)이고, `-` 면 빈은 두되 자동 실행하지 않습니다(잠금 테스트가 프록시가 붙은 `run()` 을 직접 부를 때 사용. 운영에서 주면 지각/결석 처리가 멈춤).

### fine_ledger

- 벌금 원장입니다. **append-only**: 한 번 기록한 행은 바꾸거나 지우지 않습니다.
  - 엔티티에 상태 변경 메서드가 없고, 모든 컬럼이 `updatable = false` 이며 `@Immutable` 이라 필드를 바꿔도 UPDATE가 나가지 않습니다.
  - repository는 `JpaRepository` 대신 `Repository` 를 상속해 저장과 조회만 엽니다(삭제 메서드 없음).
  - 면제는 원래 행을 고치지 않고 `type = WAIVE`, `ref_ledger_id = 원래 행` 인 행을 추가합니다.
  - 잔액은 저장하지 않고 계산합니다: `CHARGE 합 − WAIVE 합 − PAYMENT 합` (그룹 안에서 사용자별).
- 지각/결석 CHARGE
  - 결과가 **확정될 때 참석 행당 한 번만** 부과합니다. `LATE_ARRIVED` 는 사유 `LATE`, 지각비 1배(`fine_amount`). `ABSENT` 는 사유 `ABSENT`, 지각비 2배(`fine_amount × 2`). 금액은 회차 스냅샷 기준입니다.
  - `LATE`(아직 도착 전), `ARRIVED`, `EXCUSED` 는 부과하지 않습니다. `LATE` 동안 부과하지 않으므로 나중에 원장을 보정할 일이 없습니다.
  - 부과는 스케줄러만 합니다. 확정됐는데 CHARGE가 없는 행을 찾아 부과하므로, 스케줄러보다 먼저 도착해 LATE를 거치지 않은 `LATE_ARRIVED` 도 빠지지 않습니다.
  - 벌칙(TEXT) 그룹은 `amount = 0` 으로 기록해 횟수를 셉니다. 2배를 금액으로 나타낼 수 없으므로 요약에서 결석 1건을 벌칙 2회로 환산합니다. (예: 지각 2회 + 결석 1회 → 벌칙 4회)
  - `created_at` 은 auditing 대신 부과를 판정한 서버 시각입니다. `updated_at` 은 없습니다.
  - 그룹을 나간 멤버도 이미 시작한 회차의 참석 행이 남아 있으면 부과됩니다.
  - 삭제된 그룹의 회차는 스케줄러가 처리하지 않으므로 삭제 뒤에는 부과하지 않습니다. 삭제 전에 기록된 행은 남습니다. 진행 중인 회차가 있으면 그룹 삭제를 거절하므로(#36), 시작한 회차는 `CLOSED` 까지 처리되어 확정 행이 모두 부과된 뒤에야 그룹을 지울 수 있습니다.
- 중복 부과 방지 (이중 방어)
  - 애플리케이션: 이미 CHARGE가 있는 참석 행을 거릅니다.
  - DB: 부분 유니크 인덱스 `uk_fine_ledger_charge_attendance` = `(attendance_id) WHERE type = 'CHARGE'`. 검사와 저장 사이의 경합으로 겹치면 나중 저장이 거절되고 그 회차 트랜잭션이 롤백됩니다.
  - 이 인덱스는 Flyway 마이그레이션(`db/migration/V1__init_schema.sql`)에서 만듭니다. JPA `@Index(unique = true)` 는 UNIQUE 제약으로 만들어져 `WHERE` 를 붙일 수 없기 때문입니다. (엔티티에 없으므로 `ddl-auto: validate` 는 이 인덱스를 확인하지 않습니다. 제약 테스트가 확인합니다)
- 면제(WAIVE)와 납부(PAYMENT)
  - **방장만** 기록합니다. 멤버는 요약·내역 조회만 합니다. 그룹을 나간 사용자도 잔액이 남아 있으면 기록할 수 있습니다.
  - 면제: 이미 부과된 CHARGE를 방장이 사후에 취소하는 기록입니다(GPS 오류, 당일 사고 등). 미리 알리는 경우는 빠지기(`excuse_requests`)라 부과 자체가 없습니다.
    - 대상은 같은 그룹의 CHARGE 하나이고, 그 **금액 전액**을 면제합니다(부분 면제 없음). 회차·참석 행·사용자는 CHARGE에서 복사하고 사유는 비워 둡니다. 벌칙(TEXT) 회차의 CHARGE(금액 0)도 면제할 수 있습니다.
    - CHARGE 당 면제는 한 번입니다. 애플리케이션 검사와 부분 유니크 인덱스 `uk_fine_ledger_waive_ref` = `(ref_ledger_id) WHERE type = 'WAIVE'` 로 이중 방어합니다.
    - **면제된 CHARGE는 요약의 횟수(`lateCount`, `absentCount`, `penaltyCount`)에서 뺍니다.** 금액은 `chargedAmount` 에 그대로 두고 `waivedAmount` 로 빼므로 잔액 계산은 같습니다. 원장 내역에는 CHARGE와 WAIVE가 둘 다 남습니다.
  - 납부: 실제 결제(PG)가 아니라 **방장이 받은 돈을 적는 기록**입니다. 돈은 계좌이체 등 서비스 밖에서 오갑니다. 특정 CHARGE에 묶지 않고 사용자 잔액에서 뺍니다(회차·참석 행·원래 행 없음).
  - **잔액은 항상 0 이상**입니다. 납부는 1원부터 현재 잔액까지만 기록할 수 있고(`PAYMENT_EXCEEDS_BALANCE`), 면제 금액이 현재 잔액보다 크면(이미 납부 기록이 있어 잔액이 모자람) 면제를 거절합니다(`WAIVE_EXCEEDS_BALANCE`). 돌려줄 돈은 서비스 밖에서 처리합니다.
  - 동시성: 잔액 검사와 저장 사이에 같은 사용자의 다른 기록이 끼어들면 둘 다 검사를 통과해 잔액이 음수가 될 수 있습니다. 원장은 append-only 라 행 버전(`@Version`)으로 막을 수 없으므로, 면제·납부는 권한 검사를 마친 뒤 그룹 행을 잠가(`PESSIMISTIC_WRITE` → PostgreSQL `SELECT ... FOR NO KEY UPDATE`) 같은 그룹의 기록을 하나씩 진행합니다. 나중 요청은 앞 요청의 커밋을 기다렸다가 바뀐 잔액으로 판정합니다(READ COMMITTED 는 문장마다 새 스냅샷을 잡음). 스케줄러의 부과는 잔액을 늘리기만 하므로 잠그지 않고, 그룹을 참조하는 INSERT(부과, 회차 생성, 가입)는 FK 검사가 `FOR KEY SHARE` 만 잡으므로 이 잠금을 기다리지 않습니다. 거절될 요청(멤버 아님, 방장 아님)은 잠금을 잡지 않습니다.
  - 잘못 기록한 면제·납부를 되돌리는 기능은 없습니다(범위 밖).
- CHECK
  - `chk_fine_ledger_amount`: `amount >= 0`
  - `chk_fine_ledger_charge`: CHARGE면 `reason`, `meeting_id`, `attendance_id` 가 모두 있고, CHARGE가 아니면 `reason` 이 없습니다. (`attendance_id` 가 NULL인 CHARGE로 유니크 인덱스를 피하는 것도 막음)
  - `chk_fine_ledger_ref`: WAIVE면 `ref_ledger_id` 가 있고, WAIVE가 아니면 없습니다.
  - `chk_fine_ledger_payment_amount`: PAYMENT면 `amount > 0`
  - `type`, `reason` 값 목록 (enum)
- 조회 인덱스 (#86, `db/migration/V3__add_fine_ledger_group_indexes.sql`)
  - `(group_id, id)` 인덱스: 벌금 요약, 원장 내역(id 내림차순 커서), 잔액 검사. 사용자 조건은 그룹 행 안에서 거릅니다.
  - 부분 인덱스 `(group_id, ref_ledger_id) WHERE type = 'WAIVE'`: 요약에서 CHARGE 가 면제됐는지 볼 때 그 그룹의 WAIVE 만 읽습니다.
  - 원장 53만 행에서 그룹 단위 조회가 8~23ms → 0.04~0.6ms 가 됐고, 원장 INSERT 는 약 15% 느려졌습니다. 측정 방법과 실행 계획은 `docs/perf/fine-ledger-index.md`.
  - k6 부하 테스트(#88, DB CPU 2코어 제한, 노트북 한 대): 벌금 조회 API 가 변경 전에는 초당 100~120요청 사이에서 DB CPU 가 한도에 닿았고, 변경 후에는 측정한 초당 약 1,600요청까지 처리량이 목표를 따라갔고 그때 p95 2.9ms 였습니다. 초당 약 100요청에서 p95 21.0 → 6.3ms, 반복(요청 4번)당 DB CPU 약 67ms → 1.5ms(변경 후는 초당 400회 기준). `docs/perf/fine-ledger-load-test.md`.
- 통합 테스트는 원장 행을 repository로 지우지 않고 `DatabaseCleaner`(테스트 전용)로 전체 테이블을 `TRUNCATE ... CASCADE` 합니다.

## API 명세

- 인증: `Authorization: Bearer {액세스 토큰}` 헤더로 사용자를 식별합니다. 아래 열린 경로를 뺀 모든 `/api/**` 는 토큰이 있어야 합니다.
  - 토큰 없음, `Bearer` 가 아닌 방식, 빈 토큰, 위조, 형식 오류, 만료(정각부터), 토큰의 사용자가 없음 → `401 UNAUTHORIZED` (`{ "code": "UNAUTHORIZED", "message": "로그인이 필요해요." }`)
  - 열린 경로: `/api/v1/auth/**`(토큰 교환·재발급·로그아웃), `/api/v1/health`, Swagger. 이 경로에는 만료되거나 틀린 토큰이 같이 와도 무시하고 통과합니다(재발급 요청에 만료 토큰이 실려도 막히지 않음).
  - 보안 필터(`JwtAuthenticationFilter`)가 토큰을 검증하고, 컨트롤러는 `@LoginUser Long userId` 로 사용자 id를 받습니다. API 에 `@LoginUser` 를 빠뜨려도 토큰 없이 열리지 않습니다.
  - 토큰 없이 없는 API 경로를 부르면 `401` 입니다. 토큰이 있으면 `404` 입니다. `/api/**` 가 아닌 경로는 인증이 없으면 `403` 입니다(Spring 기본 로그인 페이지로 리다이렉트하지 않음).
  - CORS preflight(`OPTIONS`)는 토큰 없이 통과합니다.
- 에러 응답은 `{ "code": "...", "message": "..." }` 입니다. 모든 API 에 공통으로 나올 수 있는 코드는 아래와 같습니다.

  | 코드 | 상태 | 언제 |
  | --- | --- | --- |
  | `VALIDATION_FAILED` | 400 | 요청 값 검증 실패, 형식이 틀린 경로·쿼리 값, 필수 요청 파라미터 누락 |
  | `UNAUTHORIZED` | 401 | 인증 실패 (위 참고) |
  | `NOT_FOUND` | 404 | 토큰이 있는데 없는 경로 |
  | `METHOD_NOT_ALLOWED` | 405 | 경로는 있는데 지원하지 않는 HTTP 메서드. `Allow` 헤더에 허용 메서드 |
  | `UNSUPPORTED_MEDIA_TYPE` | 415 | 지원하지 않는 `Content-Type`. `Accept` 헤더에 받는 형식 |
  | `INTERNAL_SERVER_ERROR` | 500 | 처리하지 못한 서버 오류. 내부 메시지는 응답에 넣지 않고 서버 로그에 스택 트레이스를 남깁니다 |

  - 예외: `Accept` 에 JSON 이 없는 요청의 `406` 은 JSON 으로 쓸 수 없어 본문 없이 끝납니다. 컨트롤러에 닿기 전 필터에서 난 예외(인증 실패 `401` 제외)는 Spring 기본 에러 처리(`/error`)로 끝납니다.
  - Swagger 명세(`/v3/api-docs`)에는 `components.schemas` 에 `ErrorResponse` 와 `ErrorCode`(모든 에러 코드 enum, 설명에 코드별 HTTP 상태와 기본 메시지)가 있고, 모든 API 의 `default` 응답이 `ErrorResponse` 를 참조합니다. 인증 실패 `401` 도 같은 형식입니다. `default` 응답 설명에 위 공통 코드와 `406` 예외를 적었습니다. 엔드포인트별로 나올 수 있는 코드는 아래 API 별 "에러" 표를 봅니다.
- **응답 필드**: 응답 본문은 null 인 필드도 빼지 않고 `null` 로 보냅니다. Swagger 명세에서 응답 스키마(2xx 본문과 그 안의 객체)의 필드는 모두 `required` 이고, null 이 올 수 있는 필드만 `type` 에 `"null"` 이 있습니다(OpenAPI 3.1, 예: `"type": ["string", "null"]`, enum 이면 값 목록에도 `null`). 그래서 생성한 타입은 `profileImageUrl: string | null` 처럼 나옵니다. 요청 스키마의 필수 여부는 요청 값 검증(`@NotNull` 등)을 따릅니다.
  - 코드에서는 응답 record 의 null 가능 필드에 JSpecify `@Nullable` 을 붙이고(`ResponseSchemaCustomizer` 가 명세에 반영), 응답 DTO 를 새로 만들면 `OpenApiResponseSchemaTest` 의 null 가능 필드 목록에도 적습니다. `@Nullable` 은 이 표시에만 쓰고, 다른 코드(메서드 반환값, 매개변수)에는 붙이지 않습니다. 요청 본문에서 닿는 record(본문, 배열 항목, 그 안의 필드)를 응답에도 쓰면 명세 생성이 실패합니다(요청의 선택 입력이 필수로 보이므로).
<a id="중복-요청-방지"></a>
- **중복 요청 방지 (`Idempotency-Key`)**: 아래 표에 ★ 를 붙인 API 는 선택 헤더 `Idempotency-Key` 를 받습니다(UUID 권장). 같은 사용자가 같은 메서드·경로에 같은 키로 다시 보내면 다시 실행하지 않고 처음 성공한 응답(상태, 본문, `Location`)을 `Idempotent-Replayed: true` 헤더와 함께 돌려줍니다. 헤더가 없으면 매번 실행합니다.
  - 적용 API: 그룹 생성, 출발, 도착, 납부 기록. (그룹 참여·빠지기·면제 등은 DB 제약이나 상태 검사로 중복이 이미 막힙니다)
  - 키 형식은 1~64자 `[A-Za-z0-9_-]` 이고, 어기면 실행하지 않고 `400 IDEMPOTENCY_KEY_INVALID` 입니다. `@Idempotent` 가 아닌 API 는 헤더를 무시합니다.
  - 성공(2xx) 응답만 24시간 보관합니다. 실패한 요청은 바뀐 것이 없으므로 같은 키로 다시 보내면 다시 실행합니다.
  - 처음 요청이 끝나기 전에 같은 키가 오면 `409 IDEMPOTENCY_REQUEST_IN_PROGRESS`, 같은 키로 메서드·경로·쿼리·본문이 다른 요청을 보내면 `422 IDEMPOTENCY_KEY_REUSED` 입니다.
  - Redis 를 쓸 수 없거나 저장된 값을 읽을 수 없으면 헤더가 있는 요청은 실행하지 않고 `503 IDEMPOTENCY_UNAVAILABLE` 입니다(fail-closed).
  - 헤더를 붙인 요청은 본문을 메모리에 올려 비교하므로 본문이 64KB(바이트)를 넘으면 실행하지 않고 `413 IDEMPOTENCY_BODY_TOO_LARGE` 입니다. 본문을 감싸는 것은 액세스 토큰으로 인증된 `/api/` 아래 POST 요청뿐이고, 그 밖의 요청은 헤더가 있어도 읽지 않습니다. 이 검사는 API 를 가리기 전에 하므로, `@Idempotent` 가 아닌 API 라도 인증된 POST 에 헤더를 붙여 64KB 를 넘게 보내면 413 입니다.
  - 저장: Redis `idempotency:{사용자 id}:{메서드}:{경로}:{키}`. 처음 요청이 `SET NX` 로 "처리 중" 표시(TTL 60초)를 걸고, 끝나면 그 표시가 아직 자기 것일 때만(Lua 비교 후 변경) 결과로 바꾸거나 지웁니다.
  - 알려진 한계: DB 커밋 뒤 결과를 Redis 에 저장하지 못하면(Redis 장애, 서버 종료) "처리 중" 표시가 60초 뒤 사라지고, 그 뒤 같은 키로 다시 보내면 다시 실행됩니다. 요청 하나가 60초를 넘게 걸려도 같습니다. 납부 기록은 이때 잔액 검사(잔액보다 많이 기록할 수 없음)만 남습니다. 반대로 실패한 요청 뒤 표시를 지우지 못하면(Redis 장애) 같은 키로 다시 보내도 최대 60초 동안 `409 IDEMPOTENCY_REQUEST_IN_PROGRESS` 입니다. DB 커밋 뒤 응답을 만들다 5xx 가 나면 성공으로 저장되지 않아 같은 키로 다시 실행될 수 있습니다.
- 요청 값 검증에 실패하면 `400 VALIDATION_FAILED` 입니다. 어떤 규칙에 걸렸는지 알 수 있으면 `message` 가 `필드 이름: 안내 문구` 이고, 아니면 "입력값을 확인해 주세요." 입니다.

### 소셜 로그인

REST API가 아니라 브라우저가 이동하는 흐름입니다. Spring Security `oauth2Login` 이 처리합니다.

| 단계 | 경로 | 설명 |
| --- | --- | --- |
| 시작 | `GET /oauth2/authorization/{google\|kakao}` | 제공자 인가 페이지로 리다이렉트(`state` 포함) |
| 콜백 | `GET /login/oauth2/code/{google\|kakao}` | 제공자가 돌려보내는 주소. 토큰 교환, 사용자 정보 조회, 가입/로그인 |
| 성공 | → `{app.frontend-url}/oauth/callback?code={로그인 코드}&newUser={true\|false}` | `code` 는 1회용 로그인 코드로, 아래 `POST /api/v1/auth/token` 으로 토큰과 바꿉니다. `newUser=true` 면 첫 로그인이고, 프론트가 닉네임 설정 화면을 띄웁니다(소셜 닉네임을 미리 채움) |
| 실패 | → `{app.frontend-url}/oauth/callback?error=login_failed` | 동의 거부, `state` 불일치, 식별자 없음, 가입 중 서버 오류 등. 원인은 서버 로그에만 남깁니다(서버 오류는 WARN과 스택) |

- 제공자에서 받은 access/refresh token은 사용자 정보 조회에만 쓰고 서버에 저장하지 않습니다. 로그인 뒤 제공자 API를 부르지 않기 때문입니다.
- `oauth2Login` 을 켜도 Spring 기본 로그인 페이지(`/login`)로 리다이렉트하지 않습니다. 인증이 없으면 `/api/**` 는 `401` JSON, 그 밖의 경로는 `403` 입니다.
- 인가 요청(`state`)은 Spring 기본 저장소인 HTTP 세션에 잠깐 보관합니다. 인스턴스를 여러 대 띄우면 sticky session이나 공유 저장소가 필요합니다(Phase 7).
- 설정: `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `KAKAO_CLIENT_ID`, `KAKAO_CLIENT_SECRET` 환경 변수. 제공자 콘솔의 리다이렉트 URI는 `{서버 주소}/login/oauth2/code/{google|kakao}` 입니다.

### 인증 토큰

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `POST` | `/api/v1/auth/token` | 로그인 코드를 토큰으로 교환 | `200` + 리프레시 쿠키 |
| `POST` | `/api/v1/auth/reissue` | 리프레시 쿠키로 재발급(rotation) | `200` + 새 리프레시 쿠키 |
| `POST` | `/api/v1/auth/logout` | 로그인 세션 종료, 쿠키 삭제 | `204` |

세 API 모두 액세스 토큰 없이 부릅니다.

#### 토큰 규칙

- **로그인 코드**: `SecureRandom` 256비트(base64url 43자), 60초, 한 번만 교환할 수 있습니다. 토큰을 URL(브라우저 기록, Referer)에 싣지 않으려고 코드로 넘깁니다.
- **액세스 토큰**: JWT HS256, `sub = userId`. 발급 시각(서버 시각을 초로 내림) + 30분에 만료되고, 만료 시각 **정각부터** 거절합니다. 프론트는 메모리에만 보관합니다(localStorage 금지).
  - 서명 키는 환경 변수 `JWT_SECRET_KEY` (UTF-8 32바이트 이상). 없거나 짧으면 애플리케이션이 뜨지 않습니다. 테스트는 실행할 때마다 랜덤 키를 씁니다.
- **리프레시 토큰**: `SecureRandom` 256비트, 14일. 응답 본문에 싣지 않고 쿠키로만 주고받습니다.
  - 쿠키 `refresh_token`: `HttpOnly`, `SameSite=Strict`, `Path=/api/v1/auth`, `Max-Age=1209600`, `Secure`(`jwt.refresh-cookie-secure`, 로컬만 false)
  - 로그인(기기)마다 **세션**을 하나 만들고, 리프레시 토큰은 그 세션에 묶입니다. 한 기기의 로그아웃은 다른 기기에 영향이 없습니다.
- **Redis 저장**: 원문을 저장하지 않으므로 Redis가 유출돼도 저장된 값으로 토큰을 쓸 수 없습니다. 종류마다 키 공간이 달라 로그인 코드를 리프레시 토큰으로 쓸 수 없습니다.

  | 키 | 값 | TTL |
  | --- | --- | --- |
  | `auth:login-code:{SHA-256(코드)}` | 사용자 id | 60초 |
  | `auth:refresh-token:{SHA-256(토큰)}` | `{사용자 id}:{세션 id}` (지금 쓸 수 있는 토큰) | 14일 |
  | `auth:refresh-used:{SHA-256(토큰)}` | `{사용자 id}:{세션 id}:{처음 바꾼 시각(epoch µs)}` (방금 바꾼 토큰) | 20초 |
  | `auth:refresh-session:{세션 id}` | 사용자 id | 14일, 재발급마다 연장 |

- **로그인 코드 1회 사용**: 교환은 `GETDEL` 한 번으로 꺼내며 지웁니다. 같은 코드로 동시에 요청해도 하나만 성공하고 나머지는 `401` 입니다.
- **리프레시 토큰 교체(rotation)와 재사용 유예**: 재발급하면 쓴 토큰은 지금 토큰에서 빠지고 새 토큰을 줍니다. 다만 **처음 바꾼 시각부터 20초 동안은 같은 토큰이 다시 와도 같은 세션의 새 토큰을 줍니다.** 20초 정각부터는 `401` 입니다.
  - 받아 주는 경우: 여러 탭의 동시 재발급(모든 탭이 성공, 브라우저에는 마지막에 도착한 쿠키가 남고 모두 유효), 재발급 응답을 받기 전에 새로고침하거나 연결이 끊겨 옛 쿠키로 다시 오는 요청.
  - 유예 중에 다시 써도 유예는 늘어나지 않습니다(처음 바꾼 시각 기준). 20초 동안은 탈취한 옛 토큰으로도 재발급할 수 있어 짧게 둡니다.
  - 유예 중 재사용마다 같은 세션의 새 토큰(각각 14일)이 생깁니다. 횟수는 제한하지 않고, 로그아웃하면 모두 무효가 됩니다. 재사용을 탈취 신호로 보고 세션을 끊는 처리는 하지 않습니다.
  - 꺼내기와 유예 기록은 Redis 스크립트 하나로 원자적으로 합니다. 둘 사이에 같은 토큰의 요청이 끼면 지금 토큰도 유예 기록도 보지 못해 거절되기 때문입니다.
  - 유예 판정은 서버 시각(`Clock`) 기준입니다. 유예 기록의 TTL 은 지난 기록을 지우는 용도입니다.
  - 재발급이 `401` 이어도 **쿠키 삭제를 보내지 않습니다.** 늦게 도착한 실패 응답이 다른 탭이 방금 받은 새 쿠키를 지우지 않게 하려는 것입니다. 쓸 수 없는 쿠키가 남아도 다음 재발급이 `401` 일 뿐입니다. 프론트는 재발급 `401` 이면 다시 시도하지 않고 로그인 화면으로 갑니다.
- **로그아웃**: 쿠키의 토큰(지금 토큰이든 유예 중인 옛 토큰이든)이 속한 세션을 지웁니다. 그 세션의 토큰은 유예 중인 옛 토큰, 동시 재발급으로 갈라진 토큰까지 모두 쓸 수 없습니다. 액세스 토큰은 블랙리스트에 넣지 않고 만료(최대 30분)까지 둡니다. 프론트는 로그아웃 때 메모리의 액세스 토큰을 버립니다.
  - 한계: 바꾼 지 20초가 지난 옛 토큰으로는 세션을 찾지 못합니다. 재발급 응답을 받지 못한 채 20초가 지나 로그아웃하면, 받지 못한 새 토큰의 세션은 만료(최대 14일)까지 남습니다. 그 새 토큰은 응답에만 실렸으므로 탈취되지 않았다면 쓰일 일이 없습니다.
- **저장 형식 변경(#101)**: 세션이 없는 이전 형식(값이 사용자 id 만)의 리프레시 토큰은 거절합니다. 배포 전 변경이라 옮기지 않으며, 로컬에서는 다시 로그인합니다.
- **CORS**: `app.frontend-url` 출처만, `allowCredentials` 로 허용합니다. 프론트는 인증 API를 `credentials: 'include'` 로 부릅니다. 생성 API의 `Location` 헤더를 노출합니다.
- **배포 조건**: `SameSite=Strict` 라 프론트와 API는 같은 사이트(등록 도메인, 예: `app.example.com` 과 `api.example.com`)여야 쿠키가 실립니다. 다른 사이트로 배포하면 `SameSite=None` + CSRF 토큰이 필요합니다(Phase 7에서 확인).

#### 교환 요청

```json
{ "code": "Xy7...(43자)" }
```

#### 교환, 재발급 응답

```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "accessTokenExpiresAt": "2026-11-25T03:30:00Z"
}
```

```
Set-Cookie: refresh_token=...; Path=/api/v1/auth; Max-Age=1209600; HttpOnly; SameSite=Strict; Secure
```

#### 에러

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `INVALID_LOGIN_CODE` | 401 | 교환: 없거나 만료됐거나 이미 쓴 코드. 리프레시 쿠키를 주지 않습니다 |
| `INVALID_REFRESH_TOKEN` | 401 | 재발급: 쿠키 없음, 모르는 토큰, 바꾼 지 20초가 지난 토큰, 로그아웃한 세션의 토큰, 만료. 쿠키 삭제를 보내지 않습니다 |
| `VALIDATION_FAILED` | 400 | 교환: `code` 가 비었거나 100자 초과 |

로그아웃은 쿠키가 없거나 이미 폐기된 토큰이어도 `204` 입니다(멱등).

### 내 정보

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `GET` | `/api/v1/users/me` | 내 정보 조회 | `200` |
| `PATCH` | `/api/v1/users/me` | 닉네임 변경 | `200` (바뀐 내 정보) |

첫 로그인(`newUser=true`)이면 프론트가 `GET` 으로 소셜 닉네임을 받아 닉네임 설정 화면에 미리 채우고, `PATCH` 로 저장합니다.

#### 응답

```json
{ "id": 1, "nickname": "지각대장", "profileImageUrl": "https://..." }
```

`profileImageUrl` 은 없으면 `null` 입니다.

#### 닉네임 변경 요청

```json
{ "nickname": "지각대장" }
```

- 앞뒤의 공백과 보이지 않는 문자를 지운 뒤 1~20자여야 합니다. 길이는 지운 값의 코드 포인트로 셉니다(이모지 1개 = 1자, DB `VARCHAR(20)` 과 같음).
  - 앞뒤에서 지우는 것: 공백(NBSP, 전각 공백 포함), BOM(U+FEFF), 폭 없는 문자(U+200B 등), 한글 채움 문자(U+3164 등). 복사해 붙여넣을 때 딸려 오는 문자라, 겉보기에 같은 닉네임이 다른 값으로 저장되지 않게 합니다.
  - 가운데의 보이지 않는 문자(예: `지각` + NBSP + `대장`)는 그대로 둡니다.
  - 태그 문자(U+E0000~U+E007F)는 지우지 않습니다. 잉글랜드·스코틀랜드 깃발 이모지의 끝부분이라, 지우면 검은 깃발로 바뀝니다.
  - 숫자 앞에 붙는 기호(아랍 숫자 기호 U+0600 등)도 지우지 않습니다. 서식 문자로 분류되지만 뒤의 숫자와 함께 화면에 보입니다. (이 기호만 있으면 보이지 않는 문자뿐으로 보고 거절)
- 20자를 넘으면 **자르지 않고** 거절합니다. 소셜 닉네임(초깃값)은 잘라서 저장하지만, 사용자가 직접 입력한 값은 몰래 바꾸지 않습니다.
- 제어 문자(NUL, 가운데 줄바꿈, DEL 등)나 짝이 맞지 않는 서로게이트가 있으면 거절합니다. (NUL 은 PostgreSQL 에 저장할 수 없고, 짝 없는 서로게이트는 UTF-8 로 바꿀 수 없음)
- 보이는 글자 없이 공백(NBSP, 전각 공백 포함), 폭 없는 문자(U+200B 등), 한글 채움 문자(U+3164 등)로만 되어 있으면 공백뿐인 것으로 보고 거절합니다.
- 다른 사용자와 같은 닉네임도 허용합니다.
- 프로필 이미지는 바꿀 수 없습니다.

#### 에러

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `VALIDATION_FAILED` | 400 | `nickname` 이 없거나 null, 빈 값, 공백뿐(보이지 않는 문자뿐 포함), 제어 문자나 짝 없는 서로게이트 포함, 앞뒤의 공백과 보이지 않는 문자를 지운 뒤 20자 초과. 닉네임은 바뀌지 않습니다. `message` 는 아래 사유별 문구입니다 |
| `UNAUTHORIZED` | 401 | 토큰 없음, 틀린 토큰, 만료, 토큰의 사용자가 없음 |

`VALIDATION_FAILED` 의 `message` (프론트가 그대로 보여주므로 다른 검증 에러와 달리 `nickname: ` 같은 필드 이름 접두어가 없습니다):

| 사유 | `message` |
| --- | --- |
| 없음, null, 빈 값, 공백뿐, 보이지 않는 문자뿐 | `닉네임을 입력해 주세요.` |
| 제어 문자나 짝 없는 서로게이트 포함 | `닉네임에 쓸 수 없는 문자가 있어요.` |
| 앞뒤를 지운 뒤 20자 초과 | `닉네임은 20자까지 쓸 수 있어요.` |

- 여러 사유에 걸리면 다음 순서로 앞의 것 하나만 알려 줍니다: 앞뒤를 지운 뒤 비었음(공백·보이지 않는 문자뿐인 값, 앞뒤의 탭·줄바꿈 포함) → 쓸 수 없는 문자 → 남은 것이 보이지 않는 문자뿐(지우지 않는 태그 문자, 숫자 앞 기호) → 길이 초과. 첫째와 셋째는 문구가 같습니다. 예: 21자이면서 제어 문자가 있으면 "쓸 수 없는 문자"(길이만 줄여 다시 거절당하지 않게).
- 본문을 읽을 수 없으면(본문 없음, JSON 형식 오류, `nickname` 이 배열이나 객체) 같은 `VALIDATION_FAILED` 지만 공통 문구 `입력값을 확인해 주세요.` 입니다. 숫자나 불리언(`123`, `true`)은 JSON 변환에서 문자열(`"123"`)로 바뀌어 닉네임 규칙대로 검사합니다.
- 거절 판정은 모두 서버의 `User.changeNickname` 한 곳에서 합니다. 요청 DTO 에 Bean Validation(`@NotBlank`)을 쓰지 않는 것은 그 검사 문구에 필드 이름 접두어가 붙기 때문입니다. Swagger 명세에는 `nickname` 이 필수로 표시됩니다.

### 그룹

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `POST` | `/api/v1/meeting-groups` ★ | 그룹 생성(일회성/정기), 요청자를 방장으로 등록 | `201` + `Location` |
| `GET` | `/api/v1/meeting-groups?cursor=&size=` | 내가 속한 그룹 목록 (id 내림차순), 그룹마다 다음 회차 포함 | `200` |
| `GET` | `/api/v1/meeting-groups/{groupId}` | 그룹 상세 | `200` |
| `PATCH` | `/api/v1/meeting-groups/{groupId}` | 그룹 수정: 이름, 장소, 유예/결석/반경, 벌금 규칙 (방장만, 보낸 필드만) | `200` |
| `DELETE` | `/api/v1/meeting-groups/{groupId}` | 그룹 삭제 (soft delete, 방장만) | `204` |

#### 생성 요청

```json
{
  "name": "금요일 저녁 모임",
  "placeName": "강남역 11번 출구",
  "latitude": 37.4979,
  "longitude": 127.0276,
  "startDate": "2026-12-04",
  "meetingTime": "19:00",
  "graceMinutes": 5,
  "absentAfterMinutes": 60,
  "arrivalRadiusM": 200,
  "fineType": "MONEY",
  "fineAmount": 3000,
  "penaltyText": null
}
```

`fineType` 이 `TEXT` 면 `fineAmount` 는 무시합니다(0이나 null을 보내도 됨). `MONEY` 면 `penaltyText` 를 무시합니다(길이도 검사하지 않음).

`type` 을 생략하면 `ONE_TIME` 입니다. 일회성은 `startDate` 가 약속 날짜이고, `endDate`, `daysOfWeek` 를 보내도 무시합니다. (값의 형식은 해석되므로, 없는 요일 이름처럼 형식이 틀린 값은 `400 VALIDATION_FAILED` 입니다)

정기 모임은 `type: "RECURRING"` 과 `endDate`, `daysOfWeek` 가 필요합니다. 요일은 `MON`, `TUE`, `WED`, `THU`, `FRI`, `SAT`, `SUN` 이고, 중복은 하나로 합칩니다.

```json
{
  "type": "RECURRING",
  "name": "월수 스터디",
  "placeName": "강남역 11번 출구",
  "latitude": 37.4979,
  "longitude": 127.0276,
  "startDate": "2026-11-30",
  "endDate": "2026-12-13",
  "daysOfWeek": ["MON", "WED"],
  "meetingTime": "19:00",
  "graceMinutes": 5,
  "absentAfterMinutes": 60,
  "arrivalRadiusM": 200,
  "fineType": "MONEY",
  "fineAmount": 3000,
  "penaltyText": null
}
```

위 요청은 2026-11-30, 12-02, 12-07, 12-09 19:00 KST 회차 4개를 만듭니다.

#### 상세 응답 (생성, 수정 응답도 같음)

`endDate`, `daysOfWeek` 는 일회성이면 `null` 입니다. 정기 모임의 `daysOfWeek` 는 월요일부터 순서대로입니다(예: `["MON", "WED"]`).

```json
{
  "id": 1,
  "name": "금요일 저녁 모임",
  "type": "ONE_TIME",
  "placeName": "강남역 11번 출구",
  "latitude": 37.4979,
  "longitude": 127.0276,
  "startDate": "2026-12-04",
  "endDate": null,
  "daysOfWeek": null,
  "meetingTime": "19:00:00",
  "graceMinutes": 5,
  "absentAfterMinutes": 60,
  "arrivalRadiusM": 200,
  "fineType": "MONEY",
  "fineAmount": 3000,
  "penaltyText": null,
  "myRole": "OWNER",
  "createdAt": "2026-11-25T03:00:00Z"
}
```

#### 목록 응답

`size` 는 1~50, 기본 20입니다. 다음 페이지는 `cursor = nextCursor` 로 요청합니다.

```json
{
  "items": [
    {
      "id": 3,
      "name": "금요일 저녁 모임",
      "type": "ONE_TIME",
      "placeName": "강남역 11번 출구",
      "startDate": "2026-12-04",
      "meetingTime": "19:00:00",
      "myRole": "OWNER",
      "nextMeetingId": 12,
      "nextMeetingAt": "2026-12-04T10:00:00Z"
    }
  ],
  "nextCursor": 3,
  "hasNext": true
}
```

- `nextMeetingId`, `nextMeetingAt`: 그룹의 **다음 회차**입니다. 시작 전 회차(`SCHEDULED` 이고 약속 시각이 서버 시각보다 뒤) 중 약속 시각이 가장 이른 회차입니다. "시작 전" 조건은 그룹 수정의 스냅샷 반영 대상, 새 멤버의 참석 행 등록 대상과 같습니다.
  - 약속 시각 **정각부터**는 시작한 회차라 다음 회차가 아닙니다. 스케줄러가 아직 `ONGOING` 으로 바꾸지 않았어도 서버 시각으로 판정합니다. 진행 중인 회차는 회차 목록·상세에서 봅니다.
  - 시작 전 회차가 없으면(일회성 약속이 시작함, 정기 모임의 마지막 회차가 시작함) 둘 다 `null` 입니다.
  - 목록 한 페이지의 그룹 전부의 다음 회차를 쿼리 하나로 읽습니다(그룹 수만큼 쿼리하지 않음).
- 정렬은 그대로 id 내림차순입니다. 다음 회차 임박순 정렬은 커서 설계가 바뀌어 이번 범위에서 뺐습니다(#90).

#### 수정 요청

보낸 필드(null이 아닌 값)만 바꾸는 부분 수정입니다. 모든 필드가 선택이지만 하나는 보내야 합니다. 응답은 그룹 상세와 같습니다.

```json
{
  "name": "토요일 저녁 모임",
  "placeName": "역삼역 3번 출구",
  "latitude": 37.5006,
  "longitude": 127.0364,
  "graceMinutes": 10,
  "absentAfterMinutes": 90,
  "arrivalRadiusM": 300,
  "fineType": "MONEY",
  "fineAmount": 5000
}
```

- 필드 하나의 범위는 생성과 같습니다(이름 30자, 장소 이름 50자, 유예 0~60분, 결석 판정 1~180분, 반경 50~1000m). 이름과 장소 이름은 공백뿐이면 안 됩니다.
- `latitude`, `longitude` 는 함께 보내야 합니다.
- 여러 필드가 얽힌 규칙은 현재 값과 합친 **바뀐 뒤의 전체 규칙**으로 검사합니다. 예: 결석 판정 60분인 그룹에 `graceMinutes: 60` 만 보내면 거절합니다.
- 벌금: `fineType` 을 생략하면 지금 종류를 유지합니다. MONEY는 금액 1~1,000,000원, TEXT는 벌칙 문구(100자 이내)가 필요하고, 생성과 같이 쓰지 않는 쪽 값은 버립니다(TEXT 그룹에 `fineAmount` 만 보내면 바뀌지 않음). 종류를 바꾸면(MONEY ↔ TEXT) 새 종류의 값(`fineAmount` 또는 `penaltyText`)을 같이 보내야 합니다.
- 장소·규칙을 바꾸면 시작 전 회차의 스냅샷에만 반영합니다(`meetings` 참고). 이름만 바꾸면 회차를 건드리지 않습니다.
- 벌금 종류를 바꿔도 지난 회차의 집계는 회차 스냅샷 기준이라 바뀌지 않습니다. (요약 응답 맨 위의 `fineType`, `penaltyText` 는 그룹의 현재 값)
- 만나는 시각·날짜·요일은 회차의 `meeting_at` 을 다시 만들어야 해서 이 API로 바꿀 수 없습니다(요청 필드에 없음).

#### 에러

★ API(Idempotency-Key 헤더를 붙인 요청)는 아래 코드에 더해 [중복 요청 방지](#중복-요청-방지) 단락의 `IDEMPOTENCY_*` 코드(400, 409, 413, 422, 503)도 나올 수 있습니다. 같은 409 라도 `code` 로 구분합니다.

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `MEETING_TIME_IN_PAST` | 400 | 생성: 일회성은 약속 일시가 서버 시각 이전(같은 시각 포함), 정기는 시작일이 오늘(KST)보다 앞섬 |
| `NO_MEETING_IN_PERIOD` | 400 | 생성(정기): 기간 안에 서버 시각 뒤에 열리는 고른 요일의 회차가 없음 |
| `VALIDATION_FAILED` | 400 | 생성(정기): `endDate` 없음, 시작일보다 앞섬, 기간 90일 초과(`recurringPeriodValid`). `daysOfWeek` 없음, 빈 배열, null 포함(`recurringDaysPresent`) |
| `VALIDATION_FAILED` | 400 | 수정: 보낸 값이 없음(`anyFieldPresent`), 위도·경도 중 하나만 보냄(`coordinatesPaired`), 범위 밖 값, 바뀐 뒤 결석 판정 시간이 유예시간보다 길지 않음(`absentAfterLongerThanGrace`), 바뀐 뒤 벌금 종류의 금액·벌칙 문구가 없거나 범위 밖(`fineRuleComplete`). 메시지는 생성과 같은 `필드 이름: 안내 문구` 입니다(예: `absentAfterLongerThanGrace: 결석 판정 시간은 유예시간보다 길어야 해요.`). 그룹과 회차는 바뀌지 않습니다 |
| `GROUP_NOT_FOUND` | 404 | 상세/수정/삭제: 없거나 삭제된 그룹 |
| `NOT_GROUP_MEMBER` | 403 | 상세/수정/삭제: 그룹 멤버가 아님 |
| `OWNER_ONLY` | 403 | 수정/삭제: 방장이 아닌 일반 멤버 |
| `CONCURRENT_UPDATE` | 409 | 수정/삭제: 같은 그룹을 다른 요청(수정, 삭제)이 먼저 바꿈. 회차 스냅샷도 바뀌지 않습니다. 다시 시도 |
| `GROUP_HAS_ONGOING_MEETING` | 409 | 삭제: 진행 중인 회차(시작했고 아직 `CLOSED` 가 아님)가 있음. 회차가 끝난 뒤 다시 시도 |

검사 순서는 (요청 형식의 `VALIDATION_FAILED` →) `GROUP_NOT_FOUND` → `NOT_GROUP_MEMBER` → `OWNER_ONLY` (→ 수정은 바뀐 뒤 규칙의 `VALIDATION_FAILED`, 삭제는 `GROUP_HAS_ONGOING_MEETING`) 입니다. 거절된 요청은 그룹을 바꾸지 않습니다.

### 장소 검색

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `GET` | `/api/v1/places?query=&size=` | 그룹 생성·수정에서 고를 약속 장소 검색 (로그인 필요) | `200` |

- 백엔드가 외부 검색 제공자를 대신 부르고 결과를 아래 형식으로 돌려줍니다. 첫 제공자는 OpenStreetMap 검색(Nominatim, 국내만)입니다. 제공자를 바꿔도(도로명주소 API 등) 응답 형식은 같습니다.
  - 카카오 로컬 API 는 결과 좌표 저장을 허용하지 않아 쓰지 않습니다. 고른 장소의 좌표는 그룹에 저장해 도착 판정에 쓰기 때문입니다. OpenStreetMap 데이터(ODbL)는 출처를 표시하면 저장할 수 있습니다.
  - Nominatim 은 도로명 주소와 건물은 잘 찾지만, 상호 지점명("스타벅스 강남점")은 거의 찾지 못합니다.
  - 상호명 제공자를 검토했지만(#96) 쓰지 않습니다. 네이버 지역 검색, Google Places, Foursquare Places API 는 결과 좌표 저장을 허용하지 않습니다. 저장할 수 있는 공개 데이터(소상공인 상가(상권)정보, Foursquare 오픈 데이터)는 이름 검색 API 가 없어 우리 DB 에 직접 넣어야 합니다.
  - 그래서 도로명 주소나 건물 이름으로 찾아 고르고, 장소 이름(`placeName`)을 "스타벅스 강남점"처럼 고칩니다. 프론트는 고른 결과의 `latitude`, `longitude` 를 그대로 보내고, 서버는 이 좌표로 도착을 판정합니다. 그룹 수정에서 `placeName` 만 보내면 좌표는 바뀌지 않습니다(시작 전 회차의 장소 이름에는 반영, 그룹 수정 참고).
- `query`: 공백 문자(탭·줄바꿈, 전각 공백, NBSP 포함)가 이어진 곳을 한 칸으로 줄이고 앞뒤를 지운 뒤 1~100자(이모지 1개 = 1자). `size`: 1~10, 기본 10.
- 결과가 없으면 에러가 아니라 빈 `items` 입니다.
- **프론트는 검색 버튼·엔터에서만 부릅니다.** Nominatim 이용 정책이 글자를 칠 때마다 부르는 자동완성을 금지합니다.
- **`attribution` 을 검색 결과 근처에 그대로 표시합니다.** 제공자별 출처 문구라 제공자가 바뀌면 값도 바뀝니다.
- Nominatim 이용 정책(https://operations.osmfoundation.org/policies/nominatim/)을 서버에서 지킵니다.
  - User-Agent `OnTime/<버전> (+https://github.com/dkegldh/OnTime)`. 환경 변수 `OSM_CONTACT_EMAIL` 이 있으면 `email` 파라미터로 연락 메일을 함께 보냅니다(없으면 보내지 않음, 저장소에 적지 않음).
  - 호출은 서버 전체(모든 인스턴스)에서 초당 1회입니다. Redis 키 `place-search:nominatim:next-slot` 에 다음 호출 가능 시각을 두고 Lua 스크립트로 순서를 잡습니다. 앞 요청 때문에 기다려야 하면 최대 2초까지 기다렸다 부르고(정확히 2초 포함), 더 기다려야 하면 부르지 않고 `503` 입니다.
  - 같은 검색어(정규화한 `query`)의 결과는 Redis `place-search:result:{검색어}` 에 24시간 보관해 다시 부르지 않습니다. 결과가 없는 검색어도 보관하고, 실패는 보관하지 않습니다. 제공자에는 항상 10개를 요청해 보관하고 응답에서 `size` 개로 자릅니다.
  - 시간 제한: 연결 2초, 응답 5초. 리다이렉트는 따라가지 않습니다.
  - 알려진 한계: 순서는 각 서버의 시계로 정하므로 서버 사이 시계 차이만큼 간격이 줄 수 있습니다(서버는 NTP 로 맞춘다고 봄). 같은 검색어 요청이 동시에 캐시를 놓치면 각각 부릅니다(그래도 초당 1회는 지킴).
- Redis 를 쓸 수 없으면 캐시도 호출 제한도 쓸 수 없으므로 부르지 않고 `503` 입니다(fail-closed).

#### 응답

```json
{
  "items": [
    { "name": "강남역", "address": "서울특별시 강남구 강남대로", "latitude": 37.5002304, "longitude": 127.0268054 }
  ],
  "attribution": "© OpenStreetMap contributors"
}
```

- `name`: 장소 이름. 제공자가 이름을 주지 않으면 주소의 첫 부분
- `address`: 한국식 순서의 짧은 주소. 시·도, 시, 군, 구 다음에 도로명(+ 건물 번호), 도로명이 없으면 동·읍·면. 우편번호·나라는 넣지 않습니다. 적을 것이 없으면 `null`
- `latitude`, `longitude`: WGS84. 좌표가 없거나 범위 밖인 결과는 뺍니다

#### 에러

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `VALIDATION_FAILED` | 400 | `query` 없음, 정규화 뒤 비었거나 100자 초과(문구 `검색어를 1~100자로 입력해 주세요.`), `size` 가 1~10 밖이거나 숫자가 아님 |
| `PLACE_SEARCH_UNAVAILABLE` | 503 | 외부 검색 실패(연결 실패, 시간 초과, 2xx 가 아닌 응답(3xx 포함), 본문이 없거나 `null` 이거나 읽을 수 없음), 2초 넘게 기다려야 함, Redis 를 쓸 수 없음. 문구 `지금은 장소를 검색할 수 없어요. 잠시 후 다시 시도해 주세요.` |

### 그룹 참여

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `POST` | `/api/v1/meeting-groups/{groupId}/invite-codes` | 초대 코드 발급(재발급, 방장만) | `201` |
| `POST` | `/api/v1/meeting-groups/members` | 초대 코드로 참여, `MEMBER` 로 등록 | `201` + `Location` (그룹 상세) |
| `DELETE` | `/api/v1/meeting-groups/{groupId}/members/me` | 그룹 나가기 | `204` |
| `GET` | `/api/v1/meeting-groups/{groupId}/members?cursor=&size=` | 멤버 목록 (참여 순) | `200` |

참여 요청의 코드는 URL에 남지 않도록 본문으로 받습니다. 앞뒤 공백과 대소문자는 구분하지 않습니다.

#### 초대 코드 응답

```json
{ "code": "K7MQ2XPA", "expiresAt": "2026-12-02T03:00:00Z" }
```

#### 참여 요청

```json
{ "inviteCode": "K7MQ2XPA" }
```

응답은 그룹 상세(`myRole: "MEMBER"`)와 같습니다.

#### 멤버 목록 응답

`size` 는 1~50, 기본 20입니다. 커서는 `memberId` 입니다.

```json
{
  "items": [
    {
      "memberId": 1,
      "userId": 10,
      "nickname": "방장",
      "profileImageUrl": null,
      "role": "OWNER",
      "joinedAt": "2026-11-25T03:00:00Z"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

#### 에러

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `INVALID_INVITE_CODE` | 404 | 참여: 없는 코드, 재발급으로 무효가 된 코드, 삭제된 그룹의 코드 |
| `INVITE_CODE_EXPIRED` | 400 | 참여: 만료 시각 이후(정각 포함) |
| `ALREADY_MEMBER` | 409 | 참여: 이미 멤버 (동시 요청 포함) |
| `OWNER_CANNOT_LEAVE` | 409 | 나가기: 방장 |
| `GROUP_NOT_FOUND` | 404 | 코드 발급/나가기/멤버 목록: 없거나 삭제된 그룹 |
| `NOT_GROUP_MEMBER` | 403 | 코드 발급/나가기/멤버 목록: 그룹 멤버가 아님 |
| `OWNER_ONLY` | 403 | 코드 발급: 방장이 아닌 일반 멤버. 기존 코드는 그대로 유효합니다. |
| `CONCURRENT_UPDATE` | 409 | 코드 발급: 같은 그룹의 코드를 다른 요청이 먼저 발급/재발급. 다시 시도 |

### 회차

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `GET` | `/api/v1/meeting-groups/{groupId}/meetings?cursor=&size=` | 그룹의 회차 목록 (id 오름차순), 내 참석 상태 포함 | `200` |
| `GET` | `/api/v1/meetings/{meetingId}` | 회차 상세와 멤버별 참석 상태 | `200` |
| `POST` | `/api/v1/meetings/{meetingId}/depart` ★ | 출발 (내 상태 `READY → MOVING`) | `200` |
| `POST` | `/api/v1/meetings/{meetingId}/arrive` ★ | 도착 (내 상태 `→ ARRIVED / LATE_ARRIVED`) | `200` |

#### 목록 응답

`size` 는 1~50, 기본 20입니다. `myStatus` 는 요청자의 참석 상태이고, 참석 행이 없으면(회차가 시작한 뒤 참여) `null` 입니다.

```json
{
  "items": [
    {
      "id": 7,
      "meetingAt": "2026-12-04T10:00:00Z",
      "status": "SCHEDULED",
      "placeName": "강남역 11번 출구",
      "myStatus": "READY"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

#### 상세 응답

장소와 규칙은 회차에 복사된 값입니다. `attendances` 는 회차에 등록된 순서이고, 페이지네이션하지 않습니다(그룹 인원이 적음).

```json
{
  "id": 7,
  "groupId": 1,
  "groupName": "금요일 저녁 모임",
  "status": "SCHEDULED",
  "meetingAt": "2026-12-04T10:00:00Z",
  "placeName": "강남역 11번 출구",
  "latitude": 37.4979,
  "longitude": 127.0276,
  "graceMinutes": 5,
  "absentAfterMinutes": 60,
  "arrivalRadiusM": 200,
  "fineType": "MONEY",
  "fineAmount": 3000,
  "penaltyText": null,
  "myStatus": "READY",
  "attendances": [
    {
      "userId": 10,
      "nickname": "방장",
      "profileImageUrl": null,
      "status": "READY",
      "departedAt": null,
      "arrivedAt": null,
      "version": 0
    }
  ]
}
```

- `version`: 참석 행의 커밋된 버전(`@Version`). 바뀔 때마다 커집니다. [실시간 상태](#실시간-상태-sse) 이벤트를 거르는 데 씁니다. 출발/도착 응답에는 없습니다(커밋 전에 만든 응답이라 커밋될 버전을 모름).

#### 출발

요청 본문은 없습니다. 출발 시각은 클라이언트가 보내지 않고 서버 시각을 씁니다. 응답은 내 참석 상태입니다.

```json
{
  "userId": 10,
  "nickname": "방장",
  "profileImageUrl": null,
  "status": "MOVING",
  "departedAt": "2026-12-04T09:30:00Z",
  "arrivedAt": null
}
```

#### 도착

요청 본문은 현재 위치입니다. 위도 -90~90, 경도 -180~180, 둘 다 필수입니다. 도착 시각과 지각 판정은 서버 시각을 씁니다. 응답은 내 참석 상태입니다.

```json
{
  "latitude": 37.4981,
  "longitude": 127.0277
}
```

```json
{
  "userId": 10,
  "nickname": "방장",
  "profileImageUrl": null,
  "status": "ARRIVED",
  "departedAt": "2026-12-04T09:30:00Z",
  "arrivedAt": "2026-12-04T09:58:00Z"
}
```

#### 에러

★ API(Idempotency-Key 헤더를 붙인 요청)는 아래 코드에 더해 [중복 요청 방지](#중복-요청-방지) 단락의 `IDEMPOTENCY_*` 코드(400, 409, 413, 422, 503)도 나올 수 있습니다. 같은 409 라도 `code` 로 구분합니다.

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `GROUP_NOT_FOUND` | 404 | 목록: 없거나 삭제된 그룹 |
| `MEETING_NOT_FOUND` | 404 | 상세/출발/도착: 없는 회차, 삭제된 그룹의 회차 |
| `NOT_GROUP_MEMBER` | 403 | 목록/상세/출발/도착: 그룹 멤버가 아님 (나간 멤버 포함) |
| `MEETING_NOT_OPEN` | 409 | 출발/도착: 약속 3시간 전보다 이름 |
| `INVALID_STATE` | 409 | 출발: READY가 아님(이미 출발 등), 약속시간 + 유예 이후(정각 포함). 도착: READY/MOVING/LATE가 아님(이미 도착, 결석, 빠지기), 약속시간 + `absent_after_minutes` 이후(정각 포함). 공통: 이 회차에 내 참석 행이 없음(시작 뒤 참여) |
| `ARRIVE_TOO_FAR` | 400 | 도착: 약속 장소와의 거리가 `arrival_radius_m` 보다 멂. `message` 에 올림한 거리와 반경 (예: "약속 장소에서 210m 떨어져 있어요. 200m 안에서 눌러 주세요.") |
| `CONCURRENT_UPDATE` | 409 | 출발/도착: 같은 참석 행을 다른 요청이 먼저 바꿔(`@Version` 충돌) 서버가 한 번 다시 판정했는데, 그 재판정도 충돌함. 첫 충돌은 응답하지 않고 다시 판정한 결과(성공, `INVALID_STATE` 등)를 줍니다 |

### 실시간 상태 (SSE)

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `POST` | `/api/v1/meetings/{meetingId}/event-tickets` | 실시간 연결 토큰 발급 (회차 멤버) | `201` |
| `GET` | `/api/v1/meetings/{meetingId}/events?ticket=` | 회차 실시간 상태 스트림 (`text/event-stream`) | `200` |

회차 화면은 상세(`GET /api/v1/meetings/{meetingId}`)를 반복해서 부르지 않고, 이 스트림으로 멤버 상태와 회차 상태를 바로 받습니다. 상세 조회는 그대로 남아 있습니다(SSE 를 쓸 수 없는 환경의 대체 수단).

#### 연결 토큰

브라우저 `EventSource` 는 `Authorization` 헤더를 붙일 수 없습니다. 액세스 토큰을 쿼리에 넣으면 서버·프록시 로그에 남아 만료 전까지 모든 API 에 쓰일 수 있으므로, 회차 하나에 묶은 짧은 1회용 토큰을 씁니다.

```json
{ "ticket": "q3V...(43자)", "expiresAt": "2026-12-04T09:30:15Z" }
```

- 요청자 한 명과 회차 하나에 묶입니다. 다른 회차의 스트림에는 쓸 수 없습니다.
- 15초 안에 한 번만 쓸 수 있습니다. 연결하면 바로 지워집니다(`GETDEL`). Redis 에는 토큰 원문이 아니라 SHA-256 만 저장합니다(키 `meeting:event-ticket:{meetingId}:{해시}`).
- 쓰기 전에 가로채이면 그 15초 동안만 그 회차의 상태를 읽을 수 있습니다. 정상 사용자가 먼저 쓰면 가로챈 토큰은 쓸 수 없고, 반대로 먼저 쓰이면 정상 사용자의 연결이 실패해 드러납니다.
- 다른 회차의 스트림에 보낸 토큰은 지워지지 않고 만료까지 원래 회차에서 쓸 수 있습니다.

#### 이벤트

| 이벤트 | 언제 | `data` |
| --- | --- | --- |
| `snapshot` | 연결 직후 한 번 | 회차 상세 응답과 같은 형식 (`myStatus` 는 연결한 사용자 기준) |
| `attendance` | 참석 행 하나가 바뀜: 출발·도착 버튼, 스케줄러의 LATE/ABSENT, 빠지기 승인(EXCUSED) | `{ "userId", "status", "departedAt", "arrivedAt", "version" }` |
| `meeting` | 회차 상태가 바뀜: `SCHEDULED → ONGOING → CLOSED` | `{ "meetingId", "status" }`. `CLOSED` 를 보낸 뒤 서버가 스트림을 닫습니다 |
| `resync` | 참석 상태 말고 다른 것이 바뀜: 그룹 수정(이름·장소·규칙), 멤버 참여·나가기, 그룹 삭제 | `{ "meetingId" }`. 보낸 뒤 서버가 스트림을 닫습니다 |

- 15초마다 하트비트로 SSE 주석 줄(`:heartbeat`)을 보냅니다. 프록시가 유휴 연결을 끊지 않게 합니다.
- **커밋된 변경만 보냅니다.** 거절된 요청, 롤백된 스케줄러 처리, 낙관적 락 충돌로 실패한 변경은 나가지 않습니다.
- 연결 하나는 최대 30분입니다. 지나면 서버가 닫습니다.

#### 순서와 다시 연결

- 서버는 연결을 먼저 등록해 이벤트를 받기 시작한 뒤 `snapshot` 을 읽습니다. 반대 순서면 읽은 뒤 등록 전에 커밋된 변경이 빠집니다. 그 사이에 온 이벤트는 `snapshot` 뒤에 받은 순서대로 보냅니다.
- 그래서 `snapshot` 에 이미 반영된 `attendance` 가 뒤에 올 수 있습니다. **프론트는 같은 `userId` 의 참석 행보다 `version` 이 크지 않은 `attendance` 를 버립니다.** 회차 상태는 앞으로만 가므로 뒤로 가는 `meeting` 은 버립니다.
- 놓친 이벤트를 서버에 보관하지 않습니다(`Last-Event-ID` 를 쓰지 않음). **스트림이 끊기거나 닫히면 프론트가 새 토큰을 받아 다시 연결**하고, 새 `snapshot` 으로 맞춥니다. `EventSource` 의 자동 재연결은 이미 쓴 토큰이라 `401` 로 실패하므로, 오류가 나면 그 `EventSource` 를 닫고 새로 만듭니다. `CLOSED` 로 닫힌 뒤에는 다시 연결하지 않습니다.
- 여러 인스턴스: 변경은 커밋 뒤 Redis 채널 `meeting-events` 로 모든 인스턴스에 보내고, 각 인스턴스는 자기에게 붙은 연결에만 보냅니다. 이 인스턴스의 변경도 Redis 를 거칩니다. 받은 메시지는 스레드 하나에서 받은 순서대로 처리합니다.
- 보내기는 커밋한 스레드가 아니라 전용 스레드 하나의 큐에서 합니다. Redis 가 멈춰도(장애, 명령 시간 초과) 버튼 응답과 지각 스케줄러는 기다리지 않고 실패하지도 않습니다. 그 이벤트만 빠지고, 다시 연결할 때 `snapshot` 으로 맞춥니다. 큐(1만 건)가 가득 차면 새 이벤트를 버립니다.
- 하트비트도 전용 스레드에서 보냅니다. 지각 스케줄러와 같은 스케줄링 스레드를 쓰면, 응답을 읽지 않는 클라이언트에 쓰다 막혔을 때 지각 판정이 늦어집니다.

#### 알려진 한계

- 서로 다른 인스턴스의 변경은 Redis 에 닿는 순서대로 갑니다. 결석 시각 직전에 다른 인스턴스에서 커밋된 도착이 `CLOSED` 보다 늦게 닿으면 그 연결에서는 빠집니다. `CLOSED` 를 받으면 상세를 한 번 다시 조회하면 최종 상태를 확실히 봅니다.
- 보내기는 연결마다 차례로 합니다. 느린 클라이언트가 많으면 같은 인스턴스의 다른 연결로 가는 이벤트가 늦어질 수 있습니다. 하트비트도 스레드 하나가 차례로 보내므로, 응답을 읽지 않는 클라이언트에 쓰다 막히면 다른 연결의 하트비트가 밀립니다.
- 서버를 종료할 때 발행 큐에 남은 이벤트는 보내지 않습니다(커밋은 끝났고, 프론트가 다시 연결해 맞춥니다).
- Redis 구독이 끊겼다가 다시 붙는 동안의 이벤트는 사라지고, 이미 붙어 있던 연결은 이를 알지 못합니다. 다음 이벤트나 다시 연결(최대 30분)에서 맞춰집니다.
- 그룹 수정은 바뀐 것과 상관없이 그 그룹의 모든 회차 연결에 `resync` 를 보냅니다. 규칙이 반영되지 않는 진행 중(ONGOING) 회차도 다시 연결합니다(상세의 `groupName` 은 바뀌므로).
- 회차 목록 화면은 실시간으로 갱신하지 않습니다.

#### 에러

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `UNAUTHORIZED` | 401 | 토큰 발급: 액세스 토큰 없음 |
| `MEETING_NOT_FOUND` | 404 | 토큰 발급/연결: 없는 회차, 삭제된 그룹의 회차 |
| `NOT_GROUP_MEMBER` | 403 | 토큰 발급/연결: 그룹 멤버가 아님 (토큰을 받은 뒤 나간 경우 포함) |
| `MEETING_EVENT_TICKET_INVALID` | 401 | 연결: 토큰이 없음, 발급하지 않은 값, 이미 씀, 만료, 다른 회차의 토큰. 문구 `실시간 연결 정보가 만료됐어요. 다시 연결해 주세요.` |

연결 검사 순서는 `MEETING_EVENT_TICKET_INVALID` → `MEETING_NOT_FOUND` → `NOT_GROUP_MEMBER` 입니다. 에러 응답은 `Accept: text/event-stream` 요청에도 JSON 입니다.

### 빠지기

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `POST` | `/api/v1/meetings/{meetingId}/excuse-requests` | 빠지기 신청 (참석 행이 있는 멤버, 방장 포함) | `201` |
| `DELETE` | `/api/v1/meetings/{meetingId}/excuse-requests/me` | 내 대기 신청 취소 (`CANCELED`) | `204` |
| `POST` | `/api/v1/excuse-requests/{requestId}/approve` | 승인 (방장만, 자기 신청 포함). 신청자 참석 상태 `READY → EXCUSED` | `200` |
| `POST` | `/api/v1/excuse-requests/{requestId}/reject` | 거절 (방장만). 참석 상태는 그대로 | `200` |
| `GET` | `/api/v1/meeting-groups/{groupId}/excuse-requests?status=&cursor=&size=` | 그룹의 신청 목록 (그룹 멤버 누구나, id 내림차순) | `200` |

- 생성 응답에 `Location` 헤더는 없습니다(신청 단건 조회 API가 없음).
- 시각은 모두 서버 시각입니다. 마감(약속 24시간 전) 정각부터 네 동작 모두 거절합니다.

#### 신청 요청

본문은 생략할 수 있습니다. `reason` 은 선택이고 보낸 값 그대로(앞뒤 공백 포함) 최대 100자입니다. 앞뒤 공백을 지워 저장하고, 지운 뒤 비었으면 `null` 로 저장합니다.

```json
{ "reason": "출장이 잡혔어요" }
```

#### 응답 (신청, 승인, 거절, 목록 항목)

- `status`: `PENDING`, `APPROVED`, `REJECTED`, `CANCELED`, `EXPIRED`. `EXPIRED` 는 처리되지 않은 채 마감이 지난 신청으로, 서버 시각으로 계산한 값입니다(DB에는 `PENDING`).
- `deadlineAt`: 빠지기 마감(약속 24시간 전). `decidedAt`: 처리한 시각, 처리되지 않았으면 `null`.

```json
{
  "id": 3,
  "meetingId": 7,
  "meetingAt": "2026-12-04T10:00:00Z",
  "userId": 11,
  "nickname": "손님",
  "profileImageUrl": null,
  "status": "PENDING",
  "reason": "출장이 잡혔어요",
  "deadlineAt": "2026-12-03T10:00:00Z",
  "createdAt": "2026-11-30T03:00:00Z",
  "decidedAt": null
}
```

#### 목록

`size` 는 1~50, 기본 20입니다. 커서는 신청 `id` 입니다. `status` 를 주면 응답 상태로 거릅니다: `PENDING` 은 마감 전인 대기 신청만, `EXPIRED` 는 마감이 지난 대기 신청만입니다. 응답은 `{ "items": [...], "nextCursor": ..., "hasNext": ... }` 입니다.

#### 에러

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `MEETING_NOT_FOUND` | 404 | 신청/취소: 없는 회차, 삭제된 그룹의 회차 |
| `GROUP_NOT_FOUND` | 404 | 목록: 없거나 삭제된 그룹 |
| `EXCUSE_REQUEST_NOT_FOUND` | 404 | 승인/거절: 없는 신청, 삭제된 그룹의 신청. 취소: 내 대기 신청이 없음(승인·거절된 신청 포함) |
| `NOT_GROUP_MEMBER` | 403 | 모두: 그룹 멤버가 아님 (신청 저장 직전에 그룹을 나간 경우 포함) |
| `OWNER_ONLY` | 403 | 승인/거절: 방장이 아닌 일반 멤버 (자기 신청이어도) |
| `INVALID_STATE` | 409 | 신청: 이 회차에 내 참석 행이 없음(시작 뒤 참여), 참석 상태가 READY가 아님(이미 빠짐 등). 승인/거절: 대기 신청이 아님(이미 처리됨) |
| `EXCUSE_DEADLINE_PASSED` | 409 | 신청/취소/승인/거절: 약속 24시간 전 이후(정각 포함) |
| `EXCUSE_ALREADY_REQUESTED` | 409 | 신청: 이미 대기 신청이 있음 (동시 요청 포함) |
| `CONCURRENT_UPDATE` | 409 | 취소/승인/거절: 같은 신청이나 참석 행을 다른 요청이 먼저 바꿈. 승인/거절 도중 신청자가 그룹을 나가 신청이 지워진 경우도 포함 |
| `VALIDATION_FAILED` | 400 | 신청: `reason` 100자 초과. 목록: 없는 `status` 값, `size` 가 1~50 밖 |

검사 순서: 신청은 `MEETING_NOT_FOUND` → `NOT_GROUP_MEMBER` → `INVALID_STATE`(참석 행 없음, READY 아님) → `EXCUSE_DEADLINE_PASSED` → `EXCUSE_ALREADY_REQUESTED`. 취소는 `MEETING_NOT_FOUND` → `NOT_GROUP_MEMBER` → `EXCUSE_REQUEST_NOT_FOUND` → `EXCUSE_DEADLINE_PASSED`. 승인·거절은 `EXCUSE_REQUEST_NOT_FOUND` → `NOT_GROUP_MEMBER` → `OWNER_ONLY` → `INVALID_STATE` → `EXCUSE_DEADLINE_PASSED`. 거절된 요청은 신청과 참석 행을 바꾸지 않습니다.

### 벌금

| 메서드 | 경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| `GET` | `/api/v1/meeting-groups/{groupId}/fine-summary` | 사용자별 벌금 요약 | `200` |
| `GET` | `/api/v1/meeting-groups/{groupId}/fine-ledger?cursor=&size=&userId=` | 원장 내역 (id 내림차순 = 최신순) | `200` |
| `POST` | `/api/v1/meeting-groups/{groupId}/fine-ledger/{ledgerId}/waive` | CHARGE 전액 면제 (방장만) | `201` (추가된 원장 행) |
| `POST` | `/api/v1/meeting-groups/{groupId}/fine-ledger/payments` ★ | 납부 기록 (방장만) | `201` (추가된 원장 행) |

#### 요약 응답

- `fineType`, `penaltyText` 는 그룹의 현재 규칙입니다.
- `members` 는 현재 멤버 전원(원장 기록이 없으면 모든 값 0, 참여 순)과, 그 뒤에 원장 기록이 남은 나간 사용자(`currentMember: false`, userId 순)입니다. 요약 합계가 원장 내역과 맞도록 나간 사용자도 넣습니다. 페이지네이션하지 않습니다(그룹 인원이 적음).
- `lateCount`, `absentCount` 는 사유가 `LATE`, `ABSENT` 인 CHARGE 수입니다. 면제된 CHARGE는 세지 않습니다.
- `chargedAmount`, `waivedAmount`, `paidAmount` 는 CHARGE, WAIVE, PAYMENT 금액 합이고, `balance = chargedAmount − waivedAmount − paidAmount` 입니다(저장하지 않고 계산).
- `penaltyCount` 는 벌칙(TEXT) 회차의 CHARGE를 지각 1회, 결석 2회로 환산한 횟수입니다. TEXT 여부는 그룹의 현재 값이 아니라 **회차에 복사된 규칙**으로 봅니다. MONEY 회차의 CHARGE와 면제된 CHARGE는 세지 않습니다.
- 면제는 횟수와 금액을 모두 줄입니다. 금액은 `chargedAmount` 에 남고 `waivedAmount` 로 빠집니다.

```json
{
  "fineType": "MONEY",
  "penaltyText": null,
  "members": [
    {
      "userId": 10,
      "nickname": "방장",
      "profileImageUrl": null,
      "currentMember": true,
      "lateCount": 1,
      "absentCount": 1,
      "penaltyCount": 0,
      "chargedAmount": 9000,
      "waivedAmount": 0,
      "paidAmount": 0,
      "balance": 9000
    }
  ]
}
```

#### 원장 내역 응답

`size` 는 1~50, 기본 20입니다. 커서는 원장 `id` 이고, 다음 페이지는 `cursor = nextCursor` 로 요청합니다. `userId` 를 주면 그 사용자의 행만 줍니다(나간 사용자 포함). `reason` 은 CHARGE가 아니면, `meetingId`/`meetingAt` 은 회차가 없는 행이면, `refLedgerId` 는 WAIVE가 아니면 `null` 입니다.

```json
{
  "items": [
    {
      "id": 21,
      "type": "CHARGE",
      "reason": "ABSENT",
      "amount": 6000,
      "userId": 10,
      "nickname": "방장",
      "meetingId": 7,
      "meetingAt": "2026-12-04T10:00:00Z",
      "refLedgerId": null,
      "createdAt": "2026-12-04T11:00:00Z"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

#### 에러

★ API(Idempotency-Key 헤더를 붙인 요청)는 아래 코드에 더해 [중복 요청 방지](#중복-요청-방지) 단락의 `IDEMPOTENCY_*` 코드(400, 409, 413, 422, 503)도 나올 수 있습니다. 같은 409 라도 `code` 로 구분합니다.

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `GROUP_NOT_FOUND` | 404 | 모두: 없거나 삭제된 그룹 |
| `NOT_GROUP_MEMBER` | 403 | 모두: 그룹 멤버가 아님 (나간 멤버 포함) |
| `OWNER_ONLY` | 403 | 면제/납부: 방장이 아닌 일반 멤버 (자기 벌금이어도) |
| `FINE_LEDGER_NOT_FOUND` | 404 | 면제: 없는 원장 행, 다른 그룹의 원장 행 |
| `INVALID_STATE` | 409 | 면제: 대상이 CHARGE가 아님(WAIVE, PAYMENT) |
| `ALREADY_WAIVED` | 409 | 면제: 이미 면제된 CHARGE (동시 요청 포함) |
| `WAIVE_EXCEEDS_BALANCE` | 409 | 면제: 면제 금액이 그 사용자의 현재 잔액보다 큼(이미 납부 기록이 있음) |
| `PAYMENT_EXCEEDS_BALANCE` | 409 | 납부: 금액이 그 사용자의 현재 잔액보다 큼 (원장 기록이 없거나 벌칙 그룹이라 잔액 0인 경우 포함) |
| `VALIDATION_FAILED` | 400 | 내역: `size` 가 1~50 밖. 납부: `userId` 없음, `amount` 없음 또는 1 미만 |

면제·납부의 검사 순서: `GROUP_NOT_FOUND` → `NOT_GROUP_MEMBER` → `OWNER_ONLY` → `FINE_LEDGER_NOT_FOUND` → `INVALID_STATE` → `ALREADY_WAIVED` → 잔액. 거절된 요청은 원장에 아무것도 남기지 않습니다.

#### 면제

요청 본문은 없습니다. 응답은 추가된 WAIVE 행입니다(원장 내역 항목과 같은 형식). `refLedgerId` 는 면제한 CHARGE, `meetingId`/`meetingAt` 은 그 CHARGE의 회차입니다.

```json
{
  "id": 25,
  "type": "WAIVE",
  "reason": null,
  "amount": 6000,
  "userId": 11,
  "nickname": "손님",
  "meetingId": 7,
  "meetingAt": "2026-12-04T10:00:00Z",
  "refLedgerId": 21,
  "createdAt": "2026-12-05T03:00:00Z"
}
```

#### 납부 기록

`amount` 는 원 단위 정수이고 1부터 그 사용자의 현재 잔액까지입니다. 일부 납부도 됩니다. 응답은 추가된 PAYMENT 행입니다(`reason`, `meetingId`, `meetingAt`, `refLedgerId` 는 `null`).

```json
{ "userId": 11, "amount": 5000 }
```
