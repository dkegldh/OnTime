package com.ontime.global.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code Idempotency-Key} 통합 테스트. 실제 PostgreSQL, Redis 와 보안 필터 체인을 거친다. 실행 횟수는 DB 행 수로 센다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class IdempotencyIntegrationTest {

  private static final String GROUPS = "/api/v1/meeting-groups";
  private static final String KEY = "6f1c2a9e-0b4d-4c55-9d1e-3a7b8c9d0e1f";

  // 약속 2026-12-04 19:00 KST = 10:00Z, 지각 도착 10:10Z → 지각비 3,000원 CHARGE
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");
  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private MutableClock clock;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private StringRedisTemplate redis;
  @Autowired private IdempotencyStore store;

  private User owner;
  private User member;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
    member = userRepository.save(User.create("멤버"));
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
    Set<String> keys = redis.keys("idempotency:*");
    if (keys != null && !keys.isEmpty()) {
      redis.delete(keys);
    }
  }

  // ---- 준비 ----

  private String bearer(User user) {
    return "Bearer " + jwtProvider.issue(user.getId()).token();
  }

  private Map<String, Object> groupBody(String name) {
    return Map.ofEntries(
        Map.entry("name", name),
        Map.entry("placeName", "강남역 11번 출구"),
        Map.entry("latitude", LAT),
        Map.entry("longitude", LNG),
        Map.entry("startDate", "2026-11-28"),
        Map.entry("meetingTime", "19:00"),
        Map.entry("graceMinutes", 5),
        Map.entry("absentAfterMinutes", 60),
        Map.entry("arrivalRadiusM", 200),
        Map.entry("fineType", "MONEY"),
        Map.entry("fineAmount", 3000));
  }

  private ResultActions createGroup(User user, String key, Map<String, Object> body)
      throws Exception {
    var request =
        post(GROUPS)
            .header(HttpHeaders.AUTHORIZATION, bearer(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body));
    if (key != null) {
      request.header(IdempotencyInterceptor.HEADER, key);
    }
    return mockMvc.perform(request);
  }

  /** 방장 owner, 멤버 member, member 에게 지각비 3,000원 CHARGE 가 있는 그룹. */
  private MeetingGroup groupWithCharge() {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", LAT, LNG),
                LocalDate.of(2026, 12, 4),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    groupMemberRepository.save(GroupMember.member(group, member));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance attendance = Attendance.ready(meeting, member);
    attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
    attendanceRepository.save(attendance);
    fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM));
    return group;
  }

  private ResultActions pay(MeetingGroup group, String key, long amount) throws Exception {
    return mockMvc.perform(
        post(GROUPS + "/" + group.getId() + "/fine-ledger/payments")
            .header(HttpHeaders.AUTHORIZATION, bearer(owner))
            .header(IdempotencyInterceptor.HEADER, key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                objectMapper.writeValueAsString(
                    Map.of("userId", member.getId(), "amount", amount))));
  }

  private long groupCount() {
    return jdbcTemplate.queryForObject("select count(*) from meeting_groups", Long.class);
  }

  private long paymentCount() {
    return jdbcTemplate.queryForObject(
        "select count(*) from fine_ledger where type = 'PAYMENT'", Long.class);
  }

  // ---- 같은 키 ----

  @Test
  @DisplayName("같은 키로 그룹 생성을 두 번 보내면 한 번만 만들고, 두 번째는 첫 응답(201, 본문, Location)을 replayed 헤더와 함께 돌려준다")
  void createGroup_sameKeyTwice_executesOnceAndReplaysFirstResponse() throws Exception {
    // given
    MockHttpServletResponse first =
        createGroup(owner, KEY, groupBody("토요일 모임"))
            .andExpect(status().isCreated())
            .andExpect(header().doesNotExist(IdempotencyInterceptor.REPLAYED_HEADER))
            .andReturn()
            .getResponse();

    // when
    ResultActions second = createGroup(owner, KEY, groupBody("토요일 모임"));

    // then
    second
        .andExpect(status().isCreated())
        .andExpect(header().string(IdempotencyInterceptor.REPLAYED_HEADER, "true"))
        .andExpect(header().string(HttpHeaders.LOCATION, first.getHeader(HttpHeaders.LOCATION)));
    assertThat(second.andReturn().getResponse().getContentAsString())
        .isEqualTo(first.getContentAsString());
    assertThat(second.andReturn().getResponse().getContentType())
        .isEqualTo(first.getContentType());
    assertThat(groupCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("같은 키로 납부 기록을 두 번 보내면 납부 행은 하나이고 잔액은 한 번만 준다")
  void payment_sameKeyTwice_recordsOnce() throws Exception {
    // given: 잔액 3,000원
    MeetingGroup group = groupWithCharge();
    pay(group, KEY, 1000).andExpect(status().isCreated());

    // when
    pay(group, KEY, 1000)
        .andExpect(status().isCreated())
        .andExpect(header().string(IdempotencyInterceptor.REPLAYED_HEADER, "true"));

    // then
    assertThat(paymentCount()).isEqualTo(1);
    assertThat(fineLedgerRepository.balanceOf(group.getId(), member.getId())).isEqualTo(2000L);
  }

  @Test
  @DisplayName("같은 키로 본문이 다른 요청을 보내면 422 IDEMPOTENCY_KEY_REUSED 이고 실행하지 않는다")
  void createGroup_sameKeyDifferentBody_unprocessableAndNotExecuted() throws Exception {
    // given
    createGroup(owner, KEY, groupBody("토요일 모임")).andExpect(status().isCreated());

    // when & then
    createGroup(owner, KEY, groupBody("일요일 모임"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    assertThat(groupCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("같은 키가 처리 중이면 409 IDEMPOTENCY_REQUEST_IN_PROGRESS 이고 실행하지 않는다")
  void payment_sameKeyInProgress_conflictAndNotExecuted() throws Exception {
    // given: 같은 사용자·경로·키·본문의 요청이 처리 중
    MeetingGroup group = groupWithCharge();
    String path = GROUPS + "/" + group.getId() + "/fine-ledger/payments";
    pay(group, KEY, 1000).andExpect(status().isCreated());
    String key = IdempotencyStore.keyOf(owner.getId(), "POST", path, KEY);
    IdempotencyRecord completed =
        objectMapper.readValue(redis.opsForValue().get(key), IdempotencyRecord.class);
    redis
        .opsForValue()
        .set(
            key,
            objectMapper.writeValueAsString(
                IdempotencyRecord.inProgress("다른 요청", completed.requestHash())));
    jdbcTemplate.update("delete from fine_ledger where type = 'PAYMENT'");

    // when & then
    pay(group, KEY, 1000)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_REQUEST_IN_PROGRESS"));
    assertThat(paymentCount()).isZero();
  }

  @Test
  @DisplayName("같은 키로 납부 기록을 동시에 10번 보내도 납부 행은 하나이고, 나머지는 첫 응답을 다시 받거나 409 다")
  void payment_sameKeyConcurrently_recordsOnce() throws Exception {
    // given: 잔액 3,000원. 키가 없으면 1,000원씩 세 번까지 기록될 수 있다
    MeetingGroup group = groupWithCharge();
    int threads = 10;
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<MockHttpServletResponse>> futures = new ArrayList<>();

    // when
    try {
      for (int i = 0; i < threads; i++) {
        Callable<MockHttpServletResponse> task =
            () -> {
              ready.countDown();
              start.await();
              return pay(group, KEY, 1000).andReturn().getResponse();
            };
        futures.add(executor.submit(task));
      }
      ready.await();
      start.countDown();
      List<MockHttpServletResponse> responses = new ArrayList<>();
      for (Future<MockHttpServletResponse> future : futures) {
        responses.add(future.get(30, TimeUnit.SECONDS));
      }

      // then
      assertThat(paymentCount()).isEqualTo(1);
      List<MockHttpServletResponse> executed =
          responses.stream()
              .filter(r -> r.getStatus() == 201 && r.getHeader("Idempotent-Replayed") == null)
              .toList();
      assertThat(executed).hasSize(1);
      String firstBody = executed.get(0).getContentAsString();
      for (MockHttpServletResponse r : responses) {
        if (r.getStatus() == 409) {
          assertThat(objectMapper.readTree(r.getContentAsString()).path("code").asString())
              .isEqualTo("IDEMPOTENCY_REQUEST_IN_PROGRESS");
        } else {
          assertThat(r.getStatus()).isEqualTo(201);
          assertThat(r.getContentAsString()).isEqualTo(firstBody);
        }
      }
    } finally {
      executor.shutdownNow();
    }
  }

  // ---- 출발·도착 (200 응답) ----

  // 약속 2026-12-04 10:00Z. 버튼은 3시간 전(07:00Z)부터, 유예 끝 10:05Z 전이면 정상 출발·도착
  private static final Instant BUTTON_TIME = Instant.parse("2026-12-04T09:30:00Z");

  /** 방장 owner 가 READY 인 회차 id. */
  private Long meetingWithReadyOwner() {
    MeetingGroup group = groupWithCharge();
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
    return meeting.getId();
  }

  private ResultActions depart(Long meetingId) throws Exception {
    return mockMvc.perform(
        post("/api/v1/meetings/" + meetingId + "/depart")
            .header(HttpHeaders.AUTHORIZATION, bearer(owner))
            .header(IdempotencyInterceptor.HEADER, KEY));
  }

  private ResultActions arrive(Long meetingId) throws Exception {
    return mockMvc.perform(
        post("/api/v1/meetings/" + meetingId + "/arrive")
            .header(HttpHeaders.AUTHORIZATION, bearer(owner))
            .header(IdempotencyInterceptor.HEADER, KEY)
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(Map.of("latitude", LAT, "longitude", LNG))));
  }

  @Test
  @DisplayName("같은 키로 출발을 두 번 보내면 두 번째는 409 INVALID_STATE 가 아니라 첫 200 응답을 replayed 로 돌려준다")
  void depart_sameKeyTwice_replaysFirstResponse() throws Exception {
    // given
    Long meetingId = meetingWithReadyOwner();
    clock.setInstant(BUTTON_TIME);
    String first =
        depart(meetingId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("MOVING"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    // when
    clock.setInstant(BUTTON_TIME.plusSeconds(30));
    ResultActions second = depart(meetingId);

    // then
    second
        .andExpect(status().isOk())
        .andExpect(header().string(IdempotencyInterceptor.REPLAYED_HEADER, "true"));
    assertThat(second.andReturn().getResponse().getContentAsString()).isEqualTo(first);
  }

  @Test
  @DisplayName("같은 키로 도착을 두 번 보내면 두 번째는 첫 200 응답(도착 시각 포함)을 replayed 로 돌려주고 도착 시각은 그대로다")
  void arrive_sameKeyTwice_replaysFirstResponseAndKeepsArrivedAt() throws Exception {
    // given
    Long meetingId = meetingWithReadyOwner();
    clock.setInstant(BUTTON_TIME);
    String first =
        arrive(meetingId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ARRIVED"))
            .andExpect(jsonPath("$.arrivedAt").value(BUTTON_TIME.toString()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    // when
    clock.setInstant(BUTTON_TIME.plusSeconds(30));
    ResultActions second = arrive(meetingId);

    // then
    second
        .andExpect(status().isOk())
        .andExpect(header().string(IdempotencyInterceptor.REPLAYED_HEADER, "true"));
    assertThat(second.andReturn().getResponse().getContentAsString()).isEqualTo(first);
    Instant arrivedAt =
        jdbcTemplate.queryForObject(
            "select arrived_at from attendances where meeting_id = ? and user_id = ?",
            (rs, rowNum) -> rs.getTimestamp(1).toInstant(),
            meetingId,
            owner.getId());
    assertThat(arrivedAt).isEqualTo(BUTTON_TIME);
  }

  // ---- 범위 ----

  @Test
  @DisplayName("다른 사용자가 같은 키를 쓰면 섞이지 않고 각자 실행된다")
  void createGroup_sameKeyDifferentUsers_executeSeparately() throws Exception {
    // when
    createGroup(owner, KEY, groupBody("토요일 모임")).andExpect(status().isCreated());
    createGroup(member, KEY, groupBody("토요일 모임"))
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IdempotencyInterceptor.REPLAYED_HEADER));

    // then
    assertThat(groupCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("같은 키라도 다른 경로(다른 그룹의 납부 기록)면 섞이지 않고 각자 실행된다")
  void payment_sameKeyDifferentPath_executeSeparately() throws Exception {
    // given
    MeetingGroup first = groupWithCharge();
    MeetingGroup second = groupWithCharge();

    // when
    pay(first, KEY, 1000).andExpect(status().isCreated());
    pay(second, KEY, 1000)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IdempotencyInterceptor.REPLAYED_HEADER));

    // then
    assertThat(paymentCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("헤더가 없으면 지금처럼 보낼 때마다 실행된다")
  void createGroup_noHeader_executesEveryTime() throws Exception {
    // when
    createGroup(owner, null, groupBody("토요일 모임")).andExpect(status().isCreated());
    createGroup(owner, null, groupBody("토요일 모임")).andExpect(status().isCreated());

    // then
    assertThat(groupCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("@Idempotent 가 아닌 API(초대 코드 발급)는 헤더가 있어도 매번 실행된다")
  void inviteCode_nonIdempotentApi_headerIgnored() throws Exception {
    // given
    MeetingGroup group = groupWithCharge();

    // when
    String firstCode = issueInviteCode(group);
    String secondCode = issueInviteCode(group);

    // then
    assertThat(secondCode).isNotEqualTo(firstCode);
    assertThat(redis.keys("idempotency:*")).isEmpty();
  }

  @Test
  @DisplayName("@Idempotent 가 아닌 API(초대 코드 발급)는 형식이 틀린 키가 와도 400 으로 거절하지 않고 실행한다")
  void inviteCode_nonIdempotentApiInvalidKey_ignored() throws Exception {
    // given
    MeetingGroup group = groupWithCharge();

    // when & then
    mockMvc
        .perform(
            post(GROUPS + "/" + group.getId() + "/invite-codes")
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .header(IdempotencyInterceptor.HEADER, "abc!"))
        .andExpect(status().isCreated());
  }

  private String issueInviteCode(MeetingGroup group) throws Exception {
    String json =
        mockMvc
            .perform(
                post(GROUPS + "/" + group.getId() + "/invite-codes")
                    .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                    .header(IdempotencyInterceptor.HEADER, KEY))
            .andExpect(header().doesNotExist(IdempotencyInterceptor.REPLAYED_HEADER))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return objectMapper.readTree(json).get("code").asString();
  }

  // ---- 실패와 TTL ----

  @Test
  @DisplayName("실패한 요청(400) 뒤에는 같은 키·같은 본문으로 다시 보내면 실행된다 (실패 응답은 저장하지 않는다)")
  void createGroup_failedThenRetrySameKey_executes() throws Exception {
    // given: 약속(2026-11-28 10:00Z)이 지난 시각이라 MEETING_TIME_IN_PAST
    clock.setInstant(Instant.parse("2026-11-29T00:00:00Z"));
    createGroup(owner, KEY, groupBody("토요일 모임"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MEETING_TIME_IN_PAST"));
    clock.setInstant(MutableClockConfig.NOW);

    // when
    ResultActions retry = createGroup(owner, KEY, groupBody("토요일 모임"));

    // then
    retry
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IdempotencyInterceptor.REPLAYED_HEADER));
    assertThat(groupCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("성공한 응답은 24시간 보관한다 (TTL 이 24시간 이하이고 23시간 59분보다 길다)")
  void createGroup_success_storedForTwentyFourHours() throws Exception {
    // when
    createGroup(owner, KEY, groupBody("토요일 모임")).andExpect(status().isCreated());

    // then
    String key = IdempotencyStore.keyOf(owner.getId(), "POST", GROUPS, KEY);
    Long ttlSeconds = redis.getExpire(key, TimeUnit.SECONDS);
    assertThat(ttlSeconds)
        .isLessThanOrEqualTo(Duration.ofHours(24).toSeconds())
        .isGreaterThan(Duration.ofHours(24).minusMinutes(1).toSeconds());
  }

  @Test
  @DisplayName("저장된 값을 읽을 수 없으면(깨진 값) 실행하지 않고 503 IDEMPOTENCY_UNAVAILABLE 이다")
  void createGroup_corruptedStoredValue_unavailableAndNotExecuted() throws Exception {
    // given
    redis.opsForValue().set(IdempotencyStore.keyOf(owner.getId(), "POST", GROUPS, KEY), "{깨진");

    // when & then
    createGroup(owner, KEY, groupBody("토요일 모임"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_UNAVAILABLE"));
    assertThat(groupCount()).isZero();
  }

  @Test
  @DisplayName("헤더를 붙인 본문이 64KB 를 넘으면 413 IDEMPOTENCY_BODY_TOO_LARGE 이고 실행하지 않는다")
  void createGroup_bodyOver64Kb_tooLargeAndNotExecuted() throws Exception {
    // given: 공백으로 늘린 올바른 JSON
    String json = objectMapper.writeValueAsString(groupBody("토요일 모임"));
    String padded = " ".repeat(IdempotencyFilter.MAX_BODY_BYTES + 1 - utf8Length(json)) + json;

    // when & then
    mockMvc
        .perform(
            post(GROUPS)
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .header(IdempotencyInterceptor.HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(padded))
        .andExpect(status().isContentTooLarge())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_BODY_TOO_LARGE"));
    assertThat(groupCount()).isZero();
  }

  @Test
  @DisplayName("헤더를 붙인 본문이 정확히 64KB 면 실행한다")
  void createGroup_bodyExactly64Kb_executes() throws Exception {
    // given
    String json = objectMapper.writeValueAsString(groupBody("토요일 모임"));
    String padded = " ".repeat(IdempotencyFilter.MAX_BODY_BYTES - utf8Length(json)) + json;

    // when & then
    assertThat(utf8Length(padded)).isEqualTo(IdempotencyFilter.MAX_BODY_BYTES);
    mockMvc
        .perform(
            post(GROUPS)
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .header(IdempotencyInterceptor.HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(padded))
        .andExpect(status().isCreated());
    assertThat(groupCount()).isEqualTo(1);
  }

  /** 상한은 문자 수가 아니라 UTF-8 바이트 수다(한글은 3바이트). */
  private static int utf8Length(String value) {
    return value.getBytes(StandardCharsets.UTF_8).length;
  }

  // ---- 키 형식 ----

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(strings = {"", "abc!", "키", "a b"})
  @DisplayName("키가 비었거나 허용하지 않는 문자가 있으면 400 IDEMPOTENCY_KEY_INVALID 이고 실행하지 않는다")
  void createGroup_invalidKeyCharacters_badRequestAndNotExecuted(String key) throws Exception {
    // when & then
    createGroup(owner, key, groupBody("토요일 모임"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));
    assertThat(groupCount()).isZero();
  }

  @Test
  @DisplayName("키가 65자면 400 IDEMPOTENCY_KEY_INVALID 다")
  void createGroup_key65Chars_badRequest() throws Exception {
    // when & then
    createGroup(owner, "a".repeat(65), groupBody("토요일 모임"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));
    assertThat(groupCount()).isZero();
  }

  @Test
  @DisplayName("키가 64자(영문·숫자·-·_)면 받아들인다")
  void createGroup_key64Chars_accepted() throws Exception {
    // given
    String key = "Ab9-_".repeat(12) + "abcd";

    // when & then
    assertThat(key).hasSize(64);
    createGroup(owner, key, groupBody("토요일 모임")).andExpect(status().isCreated());
    createGroup(owner, key, groupBody("토요일 모임"))
        .andExpect(header().string(IdempotencyInterceptor.REPLAYED_HEADER, "true"));
    assertThat(groupCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("키가 1자여도 받아들인다")
  void createGroup_key1Char_accepted() throws Exception {
    // when & then
    createGroup(owner, "a", groupBody("토요일 모임")).andExpect(status().isCreated());
    assertThat(groupCount()).isEqualTo(1);
  }
}
