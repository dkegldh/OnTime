package com.ontime.meeting.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineScheduler;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** 빠지기 신청·취소·승인·거절·목록 통합 테스트. 실제 PostgreSQL, 시각은 옮길 수 있는 Clock 빈. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class ExcuseRequestControllerTest {

  private static final String GROUPS = "/api/v1/meeting-groups";
  private static final String MEETINGS = "/api/v1/meetings";
  private static final String EXCUSE_REQUESTS = "/api/v1/excuse-requests";

  // 서버 시각 2026-11-25 12:00 KST
  private static final Instant NOW = MutableClockConfig.NOW;

  // 약속 2026-11-28 19:00 KST = 10:00Z. 빠지기 마감은 24시간 전인 2026-11-27T10:00:00Z (손으로 계산한 상수)
  private static final Instant MEETING_AT = Instant.parse("2026-11-28T10:00:00Z");
  private static final Instant DEADLINE = Instant.parse("2026-11-27T10:00:00Z");
  private static final Instant JUST_BEFORE_DEADLINE = DEADLINE.minusNanos(1_000);

  // 두 번째 회차: 2026-11-30T10:00:00Z, 빠지기 마감 2026-11-29T10:00:00Z
  private static final Instant LATER_MEETING_AT = Instant.parse("2026-11-30T10:00:00Z");

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private MutableClock mutableClock;
  @Autowired private Clock clock;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Long ownerId;
  private Long guestId;
  private Long outsiderId;
  private Long groupId;
  private Long meetingId;

  @BeforeEach
  void setUp() throws Exception {
    mutableClock.setInstant(NOW);
    ownerId = userRepository.save(User.create("방장")).getId();
    guestId = userRepository.save(User.create("손님")).getId();
    outsiderId = userRepository.save(User.create("외부인")).getId();
    groupId = createGroup(ownerId);
    meetingId = meetingIdOf(groupId);
    join(guestId, issueCode(ownerId, groupId));
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 헬퍼 ----

  private String bearer(Long userId) {
    return "Bearer " + jwtProvider.issue(userId).token();
  }

  private Long createGroup(Long userId) throws Exception {
    Map<String, Object> body =
        Map.ofEntries(
            Map.entry("name", "토요일 모임"),
            Map.entry("placeName", "강남역 11번 출구"),
            Map.entry("latitude", 37.4979),
            Map.entry("longitude", 127.0276),
            Map.entry("startDate", "2026-11-28"),
            Map.entry("meetingTime", "19:00"),
            Map.entry("graceMinutes", 5),
            Map.entry("absentAfterMinutes", 60),
            Map.entry("arrivalRadiusM", 200),
            Map.entry("fineType", "MONEY"),
            Map.entry("fineAmount", 3000));
    String json =
        mockMvc
            .perform(
                post(GROUPS)
                    .header(HttpHeaders.AUTHORIZATION, bearer(userId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return objectMapper.readTree(json).get("id").asLong();
  }

  private String issueCode(Long groupOwnerId, Long groupId) throws Exception {
    String json =
        mockMvc
            .perform(
                post(GROUPS + "/" + groupId + "/invite-codes")
                    .header(HttpHeaders.AUTHORIZATION, bearer(groupOwnerId)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return objectMapper.readTree(json).get("code").asString();
  }

  private void join(Long userId, String code) throws Exception {
    mockMvc
        .perform(
            post(GROUPS + "/members")
                .header(HttpHeaders.AUTHORIZATION, bearer(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("inviteCode", code))))
        .andExpect(status().isCreated());
  }

  private Long meetingIdOf(Long groupId) {
    return jdbcTemplate.queryForObject(
        "select min(id) from meetings where group_id = ?", Long.class, groupId);
  }

  /**
   * 그룹에 약속 시각이 {@code meetingAt} 인 회차를 하나 더 만들고 방장을 READY로 등록한다. (일회성 그룹은 API로 회차가 하나만
   * 생긴다) 이후 참여하는 멤버는 시작 전 회차라 자동으로 등록된다.
   */
  private Long addMeeting(Instant meetingAt) {
    Long id =
        transactionTemplate.execute(
            s -> {
              Meeting meeting =
                  meetingRepository.save(
                      Meeting.oneTimeOf(meetingGroupRepository.findById(groupId).orElseThrow()));
              attendanceRepository.save(
                  Attendance.ready(meeting, userRepository.findById(ownerId).orElseThrow()));
              return meeting.getId();
            });
    jdbcTemplate.update(
        "update meetings set meeting_at = ? where id = ?", Timestamp.from(meetingAt), id);
    return id;
  }

  private ResultActions request(Long userId, Long meetingId, Object body) throws Exception {
    var builder =
        post(MEETINGS + "/" + meetingId + "/excuse-requests")
            .header(HttpHeaders.AUTHORIZATION, bearer(userId));
    if (body != null) {
      builder.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }
    return mockMvc.perform(builder);
  }

  private Long requestOk(Long userId, Long meetingId) throws Exception {
    String json =
        request(userId, meetingId, Map.of("reason", "출장"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return objectMapper.readTree(json).get("id").asLong();
  }

  private ResultActions approve(Long userId, Long requestId) throws Exception {
    return mockMvc.perform(
        post(EXCUSE_REQUESTS + "/" + requestId + "/approve")
            .header(HttpHeaders.AUTHORIZATION, bearer(userId)));
  }

  private ResultActions reject(Long userId, Long requestId) throws Exception {
    return mockMvc.perform(
        post(EXCUSE_REQUESTS + "/" + requestId + "/reject")
            .header(HttpHeaders.AUTHORIZATION, bearer(userId)));
  }

  private ResultActions cancel(Long userId, Long meetingId) throws Exception {
    return mockMvc.perform(
        delete(MEETINGS + "/" + meetingId + "/excuse-requests/me")
            .header(HttpHeaders.AUTHORIZATION, bearer(userId)));
  }

  private ResultActions list(Long userId, String query) throws Exception {
    return mockMvc.perform(
        get(GROUPS + "/" + groupId + "/excuse-requests" + query)
            .header(HttpHeaders.AUTHORIZATION, bearer(userId)));
  }

  private String storedStatusOf(Long requestId) {
    return jdbcTemplate.queryForObject(
        "select status from excuse_requests where id = ?", String.class, requestId);
  }

  private long requestCount() {
    return jdbcTemplate.queryForObject("select count(*) from excuse_requests", Long.class);
  }

  private String attendanceStatusOf(Long userId, Long meetingId) {
    return jdbcTemplate.queryForObject(
        "select status from attendances where user_id = ? and meeting_id = ?",
        String.class,
        userId,
        meetingId);
  }

  private void assertPendingAndReady(Long requestId) {
    assertThat(storedStatusOf(requestId)).isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "select decided_at from excuse_requests where id = ?", Timestamp.class, requestId))
        .isNull();
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("READY");
  }

  // ---- 신청 ----

  @Test
  @DisplayName("마감 1마이크로초 전에 신청하면 201 PENDING이고, 마감 시각과 회차·신청자 정보를 준다. 참석 행은 READY 그대로다")
  void request_justBeforeDeadline_createdPending() throws Exception {
    // given
    mutableClock.setInstant(JUST_BEFORE_DEADLINE);

    // when
    ResultActions result = request(guestId, meetingId, Map.of("reason", "  출장 가요  "));

    // then
    result
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.meetingId").value(meetingId))
        .andExpect(jsonPath("$.meetingAt").value(MEETING_AT.toString()))
        .andExpect(jsonPath("$.userId").value(guestId))
        .andExpect(jsonPath("$.nickname").value("손님"))
        .andExpect(jsonPath("$.status").value("PENDING"))
        .andExpect(jsonPath("$.reason").value("출장 가요"))
        .andExpect(jsonPath("$.deadlineAt").value(DEADLINE.toString()))
        .andExpect(jsonPath("$.createdAt").value(JUST_BEFORE_DEADLINE.toString()))
        .andExpect(jsonPath("$.decidedAt").value(nullValue()));
    assertThat(requestCount()).isEqualTo(1);
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("READY");
  }

  @Test
  @DisplayName("본문 없이 신청해도 201이고 사유는 null이다")
  void request_withoutBody_createdWithNullReason() throws Exception {
    // when
    ResultActions result = request(guestId, meetingId, null);

    // then
    result.andExpect(status().isCreated()).andExpect(jsonPath("$.reason").value(nullValue()));
  }

  @Test
  @DisplayName("마감 정각에 신청하면 409 EXCUSE_DEADLINE_PASSED이고 신청이 저장되지 않는다")
  void request_atDeadline_conflict() throws Exception {
    // given
    mutableClock.setInstant(DEADLINE);

    // when
    ResultActions result = request(guestId, meetingId, Map.of("reason", "출장"));

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EXCUSE_DEADLINE_PASSED"))
        .andExpect(jsonPath("$.message").value("약속 24시간 전까지만 빠질 수 있어요."));
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("사유가 100자면 201로 저장된다")
  void request_reason100_created() throws Exception {
    // when
    ResultActions result = request(guestId, meetingId, Map.of("reason", "가".repeat(100)));

    // then
    result.andExpect(status().isCreated()).andExpect(jsonPath("$.reason").value("가".repeat(100)));
  }

  @Test
  @DisplayName("사유가 101자면 400 VALIDATION_FAILED이고 저장되지 않는다")
  void request_reason101_badRequest() throws Exception {
    // when
    ResultActions result = request(guestId, meetingId, Map.of("reason", "가".repeat(101)));

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("사유 길이는 보낸 값 그대로 센다: 앞뒤 공백을 붙여 101자를 넘으면 지운 뒤 100자여도 400이다")
  void request_reason100WithPadding_badRequest() throws Exception {
    // when
    ResultActions result = request(guestId, meetingId, Map.of("reason", " " + "가".repeat(100) + " "));

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("PENDING 신청이 있어도 마감 정각에 다시 신청하면 중복보다 마감을 먼저 보고 409 EXCUSE_DEADLINE_PASSED다")
  void request_pendingExistsAtDeadline_deadlinePassedFirst() throws Exception {
    // given
    requestOk(guestId, meetingId);
    mutableClock.setInstant(DEADLINE);

    // when
    ResultActions result = request(guestId, meetingId, null);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EXCUSE_DEADLINE_PASSED"));
    assertThat(requestCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("그룹 멤버가 아니면 403 NOT_GROUP_MEMBER이고 저장되지 않는다")
  void request_nonMember_forbidden() throws Exception {
    // when
    ResultActions result = request(outsiderId, meetingId, null);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("삭제된 그룹의 회차에 신청하면 404 MEETING_NOT_FOUND다")
  void request_deletedGroup_notFound() throws Exception {
    // given
    mockMvc
        .perform(delete(GROUPS + "/" + groupId).header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
        .andExpect(status().isNoContent());

    // when
    ResultActions result = request(guestId, meetingId, null);

    // then
    result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MEETING_NOT_FOUND"));
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("회차가 시작한 뒤 참여해 참석 행이 없으면 마감보다 먼저 409 INVALID_STATE로 거절된다")
  void request_noAttendance_invalidState() throws Exception {
    // given: 약속 시각 정각에 셋째가 참여하면 그 회차에는 등록되지 않는다
    Long thirdId = userRepository.save(User.create("셋째")).getId();
    String code = issueCode(ownerId, groupId);
    mutableClock.setInstant(MEETING_AT);
    join(thirdId, code);

    // when
    ResultActions result = request(thirdId, meetingId, null);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("이미 PENDING 신청이 있으면 409 EXCUSE_ALREADY_REQUESTED이고 신청은 1개 그대로다")
  void request_alreadyPending_conflict() throws Exception {
    // given
    requestOk(guestId, meetingId);

    // when
    ResultActions result = request(guestId, meetingId, null);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EXCUSE_ALREADY_REQUESTED"));
    assertThat(requestCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("거절된 뒤에는 다시 신청할 수 있다")
  void request_afterRejected_createdAgain() throws Exception {
    // given
    Long first = requestOk(guestId, meetingId);
    reject(ownerId, first).andExpect(status().isOk());

    // when
    ResultActions result = request(guestId, meetingId, null);

    // then
    result.andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"));
    assertThat(requestCount()).isEqualTo(2);
    assertThat(storedStatusOf(first)).isEqualTo("REJECTED");
  }

  @Test
  @DisplayName("빠지기 승인된 참석 행으로 다시 신청하면 409 INVALID_STATE다")
  void request_alreadyExcused_invalidState() throws Exception {
    // given
    approve(ownerId, requestOk(guestId, meetingId)).andExpect(status().isOk());

    // when
    ResultActions result = request(guestId, meetingId, null);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(requestCount()).isEqualTo(1);
  }

  // ---- 승인 ----

  @Test
  @DisplayName("방장이 마감 1마이크로초 전에 승인하면 APPROVED가 되고 신청자의 참석 상태가 EXCUSED로 바뀐다")
  void approve_ownerJustBeforeDeadline_excusesAttendance() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mutableClock.setInstant(JUST_BEFORE_DEADLINE);

    // when
    ResultActions result = approve(ownerId, requestId);

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(requestId))
        .andExpect(jsonPath("$.status").value("APPROVED"))
        .andExpect(jsonPath("$.decidedAt").value(JUST_BEFORE_DEADLINE.toString()));
    assertThat(storedStatusOf(requestId)).isEqualTo("APPROVED");
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("EXCUSED");
    mockMvc
        .perform(get(MEETINGS + "/" + meetingId).header(HttpHeaders.AUTHORIZATION, bearer(guestId)))
        .andExpect(jsonPath("$.myStatus").value("EXCUSED"));
  }

  @Test
  @DisplayName("방장은 자기 신청도 승인할 수 있다")
  void approve_ownerOwnRequest_excusesOwner() throws Exception {
    // given
    Long requestId = requestOk(ownerId, meetingId);

    // when
    ResultActions result = approve(ownerId, requestId);

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
    assertThat(attendanceStatusOf(ownerId, meetingId)).isEqualTo("EXCUSED");
  }

  @Test
  @DisplayName("마감 정각에 승인하면 409 EXCUSE_DEADLINE_PASSED이고 신청과 참석 행이 바뀌지 않는다")
  void approve_atDeadline_conflictAndUnchanged() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mutableClock.setInstant(DEADLINE);

    // when
    ResultActions result = approve(ownerId, requestId);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EXCUSE_DEADLINE_PASSED"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("일반 멤버가 승인하면 403 OWNER_ONLY이고 바뀌지 않는다 (자기 신청이어도)")
  void approve_member_ownerOnly() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);

    // when
    ResultActions result = approve(guestId, requestId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("일반 멤버가 마감 정각에 승인하면 마감보다 권한을 먼저 보고 403 OWNER_ONLY다")
  void approve_memberAtDeadline_ownerOnlyFirst() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mutableClock.setInstant(DEADLINE);

    // when
    ResultActions result = approve(guestId, requestId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("일반 멤버가 취소된 신청을 승인하면 상태보다 권한을 먼저 보고 403 OWNER_ONLY다")
  void approve_memberOnCanceled_ownerOnlyFirst() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    cancel(guestId, meetingId).andExpect(status().isNoContent());

    // when
    ResultActions result = approve(guestId, requestId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertThat(storedStatusOf(requestId)).isEqualTo("CANCELED");
  }

  @Test
  @DisplayName("다른 그룹의 방장이 승인하면 403 NOT_GROUP_MEMBER이고 바뀌지 않는다")
  void approve_otherGroupOwner_notGroupMember() throws Exception {
    // given: 외부인은 자기 그룹의 방장이다
    createGroup(outsiderId);
    Long requestId = requestOk(guestId, meetingId);

    // when
    ResultActions result = approve(outsiderId, requestId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("없는 신청을 승인하면 멤버가 아니어도 404 EXCUSE_REQUEST_NOT_FOUND다")
  void approve_missing_notFound() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);

    // when
    ResultActions result = approve(outsiderId, requestId + 1000);

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("EXCUSE_REQUEST_NOT_FOUND"))
        .andExpect(jsonPath("$.message").value("빠지기 신청을 찾을 수 없어요."));
  }

  @Test
  @DisplayName("삭제된 그룹의 신청을 승인하면 404 EXCUSE_REQUEST_NOT_FOUND이고 바뀌지 않는다")
  void approve_deletedGroup_notFound() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mockMvc
        .perform(delete(GROUPS + "/" + groupId).header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
        .andExpect(status().isNoContent());

    // when
    ResultActions result = approve(ownerId, requestId);

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("EXCUSE_REQUEST_NOT_FOUND"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("취소된 신청을 승인하면 409 INVALID_STATE이고 참석 행은 READY 그대로다")
  void approve_canceled_invalidState() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    cancel(guestId, meetingId).andExpect(status().isNoContent());

    // when
    ResultActions result = approve(ownerId, requestId);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(storedStatusOf(requestId)).isEqualTo("CANCELED");
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("READY");
  }

  // ---- 거절 ----

  @Test
  @DisplayName("방장이 거절하면 REJECTED가 되고 참석 행은 READY 그대로다")
  void reject_owner_rejectedAndAttendanceStillReady() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);

    // when
    ResultActions result = reject(ownerId, requestId);

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REJECTED"))
        .andExpect(jsonPath("$.decidedAt").value(NOW.toString()));
    assertThat(storedStatusOf(requestId)).isEqualTo("REJECTED");
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("READY");
  }

  @Test
  @DisplayName("일반 멤버가 거절하면 403 OWNER_ONLY이고 바뀌지 않는다")
  void reject_member_ownerOnly() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);

    // when
    ResultActions result = reject(guestId, requestId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("마감 정각에 거절하면 409 EXCUSE_DEADLINE_PASSED이고 바뀌지 않는다")
  void reject_atDeadline_conflict() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mutableClock.setInstant(DEADLINE);

    // when
    ResultActions result = reject(ownerId, requestId);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EXCUSE_DEADLINE_PASSED"));
    assertPendingAndReady(requestId);
  }

  // ---- 취소 ----

  @Test
  @DisplayName("신청자가 마감 1마이크로초 전에 취소하면 204이고 신청은 CANCELED로 남는다")
  void cancel_ownRequestJustBeforeDeadline_canceled() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mutableClock.setInstant(JUST_BEFORE_DEADLINE);

    // when
    ResultActions result = cancel(guestId, meetingId);

    // then
    result.andExpect(status().isNoContent());
    assertThat(storedStatusOf(requestId)).isEqualTo("CANCELED");
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("READY");
  }

  @Test
  @DisplayName("마감 정각에 취소하면 409 EXCUSE_DEADLINE_PASSED이고 바뀌지 않는다")
  void cancel_atDeadline_conflict() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    mutableClock.setInstant(DEADLINE);

    // when
    ResultActions result = cancel(guestId, meetingId);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EXCUSE_DEADLINE_PASSED"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("내 PENDING 신청이 없으면 404 EXCUSE_REQUEST_NOT_FOUND이고, 다른 멤버의 신청은 취소되지 않는다")
  void cancel_noOwnPending_notFoundAndOthersUntouched() throws Exception {
    // given: 손님만 신청했다
    Long requestId = requestOk(guestId, meetingId);

    // when: 방장이 같은 회차의 "내 신청" 취소
    ResultActions result = cancel(ownerId, meetingId);

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("EXCUSE_REQUEST_NOT_FOUND"));
    assertPendingAndReady(requestId);
  }

  @Test
  @DisplayName("이미 승인된 신청은 취소할 수 없다: 404 EXCUSE_REQUEST_NOT_FOUND이고 EXCUSED 그대로다")
  void cancel_approved_notFound() throws Exception {
    // given
    Long requestId = requestOk(guestId, meetingId);
    approve(ownerId, requestId).andExpect(status().isOk());

    // when
    ResultActions result = cancel(guestId, meetingId);

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("EXCUSE_REQUEST_NOT_FOUND"));
    assertThat(storedStatusOf(requestId)).isEqualTo("APPROVED");
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("EXCUSED");
  }

  @Test
  @DisplayName("그룹 멤버가 아니면 취소는 403 NOT_GROUP_MEMBER다")
  void cancel_nonMember_forbidden() throws Exception {
    // when
    ResultActions result = cancel(outsiderId, meetingId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
  }

  // ---- 목록 ----

  @Test
  @DisplayName("마감 정각부터 처리되지 않은 신청은 EXPIRED로 보이고, status 필터도 같은 경계로 PENDING/EXPIRED를 나눈다")
  void list_atDeadline_pendingShownAsExpiredAndFilteredByBoundary() throws Exception {
    // given: 첫 회차(마감 11-27T10:00Z)와 두 번째 회차(마감 11-29T10:00Z)에 손님이 각각 신청
    Long laterMeetingId = addMeeting(LATER_MEETING_AT);
    Long thirdId = userRepository.save(User.create("셋째")).getId();
    join(thirdId, issueCode(ownerId, groupId));
    Long early = requestOk(thirdId, meetingId);
    Long later = requestOk(thirdId, laterMeetingId);

    // when & then: 마감 1마이크로초 전에는 둘 다 PENDING
    mutableClock.setInstant(JUST_BEFORE_DEADLINE);
    list(guestId, "?status=PENDING").andExpect(jsonPath("$.items", hasSize(2)));
    list(guestId, "?status=EXPIRED").andExpect(jsonPath("$.items", hasSize(0)));

    // when & then: 첫 회차 마감 정각부터 첫 신청만 EXPIRED (DB에는 PENDING 그대로)
    mutableClock.setInstant(DEADLINE);
    list(guestId, "")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(2)))
        .andExpect(jsonPath("$.items[0].id").value(later))
        .andExpect(jsonPath("$.items[0].status").value("PENDING"))
        .andExpect(jsonPath("$.items[1].id").value(early))
        .andExpect(jsonPath("$.items[1].status").value("EXPIRED"))
        .andExpect(jsonPath("$.items[1].deadlineAt").value(DEADLINE.toString()));
    list(guestId, "?status=PENDING")
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(later));
    list(guestId, "?status=EXPIRED")
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(early));
    assertThat(storedStatusOf(early)).isEqualTo("PENDING");
  }

  @Test
  @DisplayName("EXPIRED 필터는 마감이 지난 회차의 처리된 신청을, PENDING 필터는 마감 전 회차의 처리된 신청을 섞지 않는다")
  void list_pendingAndExpiredFilters_excludeDecidedRequests() throws Exception {
    // given: 두 회차 모두에 거절된 신청 하나와 다시 낸 PENDING 신청 하나
    Long laterMeetingId = addMeeting(LATER_MEETING_AT);
    Long thirdId = userRepository.save(User.create("셋째")).getId();
    join(thirdId, issueCode(ownerId, groupId));
    reject(ownerId, requestOk(thirdId, meetingId)).andExpect(status().isOk());
    Long earlyPending = requestOk(thirdId, meetingId);
    reject(ownerId, requestOk(thirdId, laterMeetingId)).andExpect(status().isOk());
    Long laterPending = requestOk(thirdId, laterMeetingId);

    // when: 첫 회차 마감 정각 (첫 회차는 마감 지남, 두 번째 회차는 마감 전)
    mutableClock.setInstant(DEADLINE);

    // then
    list(guestId, "?status=EXPIRED")
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(earlyPending));
    list(guestId, "?status=PENDING")
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(laterPending));
    list(guestId, "?status=REJECTED").andExpect(jsonPath("$.items", hasSize(2)));
  }

  @Test
  @DisplayName("status 필터는 처리된 상태도 거른다: APPROVED만 요청하면 승인된 신청만 온다")
  void list_approvedFilter_returnsOnlyApproved() throws Exception {
    // given
    Long approved = requestOk(guestId, meetingId);
    approve(ownerId, approved).andExpect(status().isOk());
    requestOk(ownerId, meetingId);

    // when
    ResultActions result = list(ownerId, "?status=APPROVED");

    // then
    result
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(approved))
        .andExpect(jsonPath("$.items[0].status").value("APPROVED"));
  }

  @Test
  @DisplayName("목록은 id 내림차순 커서 페이지네이션이다: 마지막 페이지는 hasNext=false, 커서 다음 항목만 온다")
  void list_cursorPagination() throws Exception {
    // given
    Long first = requestOk(guestId, meetingId);
    Long second = requestOk(ownerId, meetingId);

    // when & then
    list(guestId, "?size=1")
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(second))
        .andExpect(jsonPath("$.hasNext").value(true))
        .andExpect(jsonPath("$.nextCursor").value(second));
    list(guestId, "?size=1&cursor=" + second)
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].id").value(first))
        .andExpect(jsonPath("$.hasNext").value(false))
        .andExpect(jsonPath("$.nextCursor").value(nullValue()));
  }

  @Test
  @DisplayName("다른 그룹의 신청은 목록에 나오지 않는다")
  void list_otherGroupRequests_excluded() throws Exception {
    // given: 외부인의 그룹에도 신청이 있다
    Long otherGroupId = createGroup(outsiderId);
    requestOk(outsiderId, meetingIdOf(otherGroupId));
    Long mine = requestOk(guestId, meetingId);

    // when
    ResultActions result = list(guestId, "");

    // then
    result.andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].id").value(mine));
  }

  @Test
  @DisplayName("그룹 멤버가 아니면 목록은 403 NOT_GROUP_MEMBER다")
  void list_nonMember_forbidden() throws Exception {
    // when
    ResultActions result = list(outsiderId, "");

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
  }

  @Test
  @DisplayName("없는 status 값이면 목록은 400 VALIDATION_FAILED다")
  void list_unknownStatus_badRequest() throws Exception {
    // when
    ResultActions result = list(guestId, "?status=WAITING");

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 51})
  @DisplayName("size가 1~50 밖이면 목록은 400 VALIDATION_FAILED다 (1과 50은 허용)")
  void list_sizeOutOfRange_badRequest(int size) throws Exception {
    // when
    ResultActions result = list(guestId, "?size=" + size);

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    list(guestId, "?size=" + (size == 0 ? 1 : 50)).andExpect(status().isOk());
  }

  // ---- 다른 기능과의 연동 ----

  @Test
  @DisplayName("그룹을 나가면 시작 전 회차의 참석 행과 함께 신청도 지워지고, 다시 참여하면 새로 신청할 수 있다")
  void leave_deletesRequestsOfUpcomingMeetings() throws Exception {
    // given
    requestOk(guestId, meetingId);

    // when
    mockMvc
        .perform(
            delete(GROUPS + "/" + groupId + "/members/me")
                .header(HttpHeaders.AUTHORIZATION, bearer(guestId)))
        .andExpect(status().isNoContent());

    // then
    assertThat(requestCount()).isZero();
    join(guestId, issueCode(ownerId, groupId));
    request(guestId, meetingId, null).andExpect(status().isCreated());
  }

  @Test
  @DisplayName("승인으로 EXCUSED가 된 멤버는 결석 시각이 지나도 스케줄러가 바꾸거나 벌금을 매기지 않는다 (READY인 방장은 결석 부과)")
  void approvedExcuse_notChargedByScheduler() throws Exception {
    // given
    approve(ownerId, requestOk(guestId, meetingId)).andExpect(status().isOk());
    // 결석 시각 = 약속 + 60분 = 2026-11-28T11:00:00Z
    Instant absentFrom = Instant.parse("2026-11-28T11:00:00Z");
    mutableClock.setInstant(absentFrom);

    // when
    int failed = new AttendanceDeadlineScheduler(attendanceDeadlineService, clock).runAt(absentFrom);

    // then
    assertThat(failed).isZero();
    assertThat(attendanceStatusOf(guestId, meetingId)).isEqualTo("EXCUSED");
    assertThat(attendanceStatusOf(ownerId, meetingId)).isEqualTo("ABSENT");
    List<Long> chargedUsers =
        jdbcTemplate.queryForList("select user_id from fine_ledger where type = 'CHARGE'", Long.class);
    assertThat(chargedUsers).containsExactly(ownerId);
  }
}
