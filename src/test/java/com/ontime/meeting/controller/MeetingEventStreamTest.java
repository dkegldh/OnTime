package com.ontime.meeting.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.service.FineChargeService;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.dto.UpdateMeetingGroupRequest;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.group.service.GroupMemberService;
import com.ontime.group.service.MeetingGroupService;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.dto.AttendanceChangedEvent;
import com.ontime.meeting.dto.MeetingEventMessage;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.meeting.service.ExcuseRequestService;
import com.ontime.meeting.service.MeetingEventHub;
import com.ontime.meeting.service.MeetingEventRelay;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.support.SseTestClient;
import com.ontime.support.SseTestClient.Event;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 회차 실시간 상태(SSE, #98). 실제 서버(랜덤 포트)에 HTTP 로 연결해 이벤트를 읽는다.
 *
 * <p>이 인스턴스의 변경도 Redis 채널을 거쳐 연결에 닿으므로, 여기서 받은 이벤트는 모두 Redis 를 지나온 것이다. "이벤트가 나가지
 * 않음"은 시간을 기다리지 않고, 확인 뒤에 표시 이벤트를 Redis 에 직접 보내 그것이 다음 이벤트인지로 본다(Redis 채널과 받는 쪽은
 * 순서를 지킨다).
 *
 * <p>요청마다 별도 트랜잭션이 커밋돼야 이벤트가 나가므로 클래스에 {@code @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서
 * 정리한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class MeetingEventStreamTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분. (기대값은 손으로 계산한 상수)
  private static final Instant BUTTON_OPEN = Instant.parse("2026-12-31T09:30:00Z");
  private static final Instant AFTER_GRACE = Instant.parse("2026-12-31T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");
  // MutableClockConfig.NOW(2026-11-25T03:00:00Z) + 연결 토큰 15초
  private static final Instant TICKET_EXPIRES_AT = Instant.parse("2026-11-25T03:00:15Z");
  private static final double PLACE_LAT = 37.4979;
  private static final double PLACE_LNG = 127.0276;
  // 약속 장소에서 북쪽으로 약 1.1km. 반경 200m 밖.
  private static final double FAR_LAT = 37.5079;

  @LocalServerPort private int port;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JwtProvider jwtProvider;
  @MockitoSpyBean private StringRedisTemplate redis;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MutableClock clock;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private ExcuseRequestService excuseRequestService;
  @Autowired private GroupMemberService groupMemberService;
  @Autowired private MeetingGroupService meetingGroupService;
  @Autowired private MeetingEventHub hub;
  @Autowired private MeetingEventRelay relay;
  @MockitoSpyBean private FineChargeService fineChargeService;

  private final HttpClient http = HttpClient.newHttpClient();
  private final List<SseTestClient> clients = new ArrayList<>();
  private RestClient rest;

  private User owner;
  private User member;
  private User outsider;
  private MeetingGroup group;
  private Meeting meeting;
  private Meeting otherMeeting;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    rest =
        RestClient.builder()
            .requestFactory(new JdkClientHttpRequestFactory(http))
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    owner = userRepository.save(User.create("방장"));
    member = userRepository.save(User.create("멤버"));
    outsider = userRepository.save(User.create("남"));
    group = saveGroup("금요일 모임");
    groupMemberRepository.save(GroupMember.owner(group, owner));
    groupMemberRepository.save(GroupMember.member(group, member));
    meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
    attendanceRepository.save(Attendance.ready(meeting, member));

    MeetingGroup otherGroup = saveGroup("다른 모임");
    groupMemberRepository.save(GroupMember.owner(otherGroup, owner));
    otherMeeting = meetingRepository.save(Meeting.oneTimeOf(otherGroup));
    attendanceRepository.save(Attendance.ready(otherMeeting, owner));
  }

  @AfterEach
  void tearDown() {
    clients.forEach(SseTestClient::close);
    Mockito.reset(fineChargeService, redis);
    Set<String> tickets = redis.keys("meeting:event-ticket:*");
    if (tickets != null && !tickets.isEmpty()) {
      redis.delete(tickets);
    }
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private MeetingGroup saveGroup(String name) {
    return meetingGroupRepository.save(
        MeetingGroup.createOneTime(
            name,
            Place.of("강남역", PLACE_LAT, PLACE_LNG),
            LocalDate.of(2026, 12, 31),
            LocalTime.of(19, 0),
            ArrivalRule.of(5, 60, 200),
            FineRule.money(3000),
            MutableClockConfig.NOW));
  }

  // ---- 요청 ----

  private String bearer(User user) {
    return "Bearer " + jwtProvider.issue(user.getId()).token();
  }

  private ResponseEntity<String> issueTicket(User user, Long meetingId) {
    return rest.post()
        .uri("/api/v1/meetings/{id}/event-tickets", meetingId)
        .header(HttpHeaders.AUTHORIZATION, bearer(user))
        .retrieve()
        .toEntity(String.class);
  }

  private String ticket(User user, Long meetingId) {
    ResponseEntity<String> response = issueTicket(user, meetingId);
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    return json(response.getBody()).get("ticket").asString();
  }

  private SseTestClient open(Long meetingId, String ticket) {
    SseTestClient client =
        SseTestClient.connect(
            http,
            URI.create(
                "http://localhost:" + port + "/api/v1/meetings/" + meetingId + "/events?ticket="
                    + ticket));
    clients.add(client);
    return client;
  }

  /** 연결하고 첫 이벤트(snapshot)까지 읽는다. */
  private SseTestClient connected(User user, Meeting target) throws Exception {
    SseTestClient client = open(target.getId(), ticket(user, target.getId()));
    assertThat(client.status()).isEqualTo(200);
    assertThat(client.next().name()).isEqualTo("snapshot");
    return client;
  }

  /** 토큰 없이(Accept: text/event-stream) 스트림을 부른 응답. 에러 응답을 본다. */
  private ResponseEntity<String> getStream(Long meetingId, String query) {
    return rest.get()
        .uri("/api/v1/meetings/" + meetingId + "/events" + query)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .retrieve()
        .toEntity(String.class);
  }

  private ResponseEntity<String> post(User user, String path, String body) {
    return rest.post()
        .uri(path)
        .header(HttpHeaders.AUTHORIZATION, bearer(user))
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .toEntity(String.class);
  }

  /**
   * 표시 이벤트를 실제 이벤트와 같은 발행 큐({@link MeetingEventRelay#publish})로 보낸다. 큐는 스레드 하나라, 앞서 커밋된
   * 변경의 이벤트가 있었다면 표시보다 먼저 나간다.
   */
  private void sendMarker(Long meetingId, Long userId) {
    relay.publish(
        MeetingEventMessage.attendance(
            meetingId,
            new AttendanceChangedEvent(userId, AttendanceStatus.MOVING, null, null, 999L)));
  }

  /** 다른 인스턴스가 보낸 것처럼 Redis 채널에 표시 이벤트를 직접 보낸다. */
  private void sendRawMarker(Long meetingId, Long userId) {
    redis.convertAndSend(
        MeetingEventRelay.CHANNEL,
        "{\"type\":\"ATTENDANCE\",\"meetingId\":" + meetingId + ",\"attendance\":{\"userId\":"
            + userId + ",\"status\":\"MOVING\",\"departedAt\":null,\"arrivedAt\":null,"
            + "\"version\":999}}");
  }

  private static void assertMarker(Event event) {
    assertThat(event.name()).isEqualTo("attendance");
    assertThat(event.data()).contains("\"version\":999");
  }

  private JsonNode json(String body) {
    return objectMapper.readTree(body);
  }

  private void assertError(ResponseEntity<String> response, int status, String code) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(json(response.getBody()).get("code").asString()).isEqualTo(code);
  }

  // ---- 연결 토큰 ----

  @Test
  @DisplayName("연결 토큰은 201 로 발급되고 15초 뒤 만료 시각과, Redis 에 15초 이하 TTL 로 저장된다")
  void issueTicket_member_returnsTicketExpiringIn15Seconds() {
    // when
    ResponseEntity<String> response = issueTicket(member, meeting.getId());

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    JsonNode body = json(response.getBody());
    assertThat(body.get("ticket").asString()).hasSize(43);
    assertThat(Instant.parse(body.get("expiresAt").asString())).isEqualTo(TICKET_EXPIRES_AT);
    Set<String> keys = redis.keys("meeting:event-ticket:" + meeting.getId() + ":*");
    assertThat(keys).hasSize(1);
    Long ttl = redis.getExpire(keys.iterator().next());
    assertThat(ttl).isBetween(1L, 15L);
  }

  @Test
  @DisplayName("그룹 멤버가 아니면 연결 토큰 발급은 403 NOT_GROUP_MEMBER")
  void issueTicket_outsider_forbidden() {
    // when
    ResponseEntity<String> response = issueTicket(outsider, meeting.getId());

    // then
    assertError(response, 403, "NOT_GROUP_MEMBER");
    assertThat(redis.keys("meeting:event-ticket:*")).isEmpty();
  }

  @Test
  @DisplayName("삭제된 그룹의 회차는 멤버가 아니어도 404 MEETING_NOT_FOUND 가 먼저다")
  void issueTicket_outsiderOnDeletedGroupMeeting_notFound() {
    // given
    meetingGroupService.delete(owner.getId(), group.getId());

    // when
    ResponseEntity<String> response = issueTicket(outsider, meeting.getId());

    // then
    assertError(response, 404, "MEETING_NOT_FOUND");
    assertThat(redis.keys("meeting:event-ticket:*")).isEmpty();
  }

  @Test
  @DisplayName("없는 회차의 연결 토큰 발급은 404 MEETING_NOT_FOUND")
  void issueTicket_unknownMeeting_notFound() {
    // when
    ResponseEntity<String> response = issueTicket(member, 999_999L);

    // then
    assertError(response, 404, "MEETING_NOT_FOUND");
    assertThat(redis.keys("meeting:event-ticket:*")).isEmpty();
  }

  @Test
  @DisplayName("액세스 토큰 없이 연결 토큰을 발급받을 수 없다")
  void issueTicket_noAccessToken_unauthorized() {
    // when
    ResponseEntity<String> response =
        rest.post()
            .uri("/api/v1/meetings/{id}/event-tickets", meeting.getId())
            .retrieve()
            .toEntity(String.class);

    // then
    assertError(response, 401, "UNAUTHORIZED");
  }

  // ---- 연결 거절 ----

  @Test
  @DisplayName("같은 연결 토큰은 한 번만 쓸 수 있고, 두 번째 연결은 401 MEETING_EVENT_TICKET_INVALID")
  void connect_reusedTicket_unauthorized() throws Exception {
    // given
    String ticket = ticket(member, meeting.getId());
    SseTestClient first = open(meeting.getId(), ticket);
    assertThat(first.status()).isEqualTo(200);

    // when
    ResponseEntity<String> second = getStream(meeting.getId(), "?ticket=" + ticket);

    // then
    assertError(second, 401, "MEETING_EVENT_TICKET_INVALID");
  }

  @Test
  @DisplayName("다른 회차의 연결 토큰은 401 이고, 그 토큰은 원래 회차에서 아직 쓸 수 있다")
  void connect_ticketOfOtherMeeting_unauthorizedAndOriginalStillUsable() throws Exception {
    // given
    String ticketForOther = ticket(owner, otherMeeting.getId());

    // when
    ResponseEntity<String> response = getStream(meeting.getId(), "?ticket=" + ticketForOther);

    // then
    assertError(response, 401, "MEETING_EVENT_TICKET_INVALID");
    SseTestClient original = open(otherMeeting.getId(), ticketForOther);
    assertThat(original.status()).isEqualTo(200);
  }

  @ParameterizedTest(name = "쿼리 \"{0}\"")
  @ValueSource(strings = {"", "?ticket=", "?ticket=not-issued"})
  @DisplayName("연결 토큰이 없거나, 비었거나, 발급하지 않은 값이면 401 MEETING_EVENT_TICKET_INVALID")
  void connect_missingOrUnknownTicket_unauthorized(String query) {
    // when
    ResponseEntity<String> response = getStream(meeting.getId(), query);

    // then
    assertError(response, 401, "MEETING_EVENT_TICKET_INVALID");
    assertThat(hub.connectionCount(meeting.getId())).isZero();
  }

  @Test
  @DisplayName("토큰을 받은 뒤 그룹을 나가면 연결은 403 NOT_GROUP_MEMBER 이고 연결이 남지 않는다")
  void connect_leftGroupAfterIssue_forbidden() {
    // given
    String ticket = ticket(member, meeting.getId());
    groupMemberService.leave(member.getId(), group.getId());

    // when
    ResponseEntity<String> response = getStream(meeting.getId(), "?ticket=" + ticket);

    // then
    assertError(response, 403, "NOT_GROUP_MEMBER");
    assertThat(hub.connectionCount(meeting.getId())).isZero();
  }

  @Test
  @DisplayName("토큰을 받은 뒤 그룹이 삭제되면 연결은 404 MEETING_NOT_FOUND")
  void connect_groupDeletedAfterIssue_notFound() {
    // given
    String ticket = ticket(member, meeting.getId());
    meetingGroupService.delete(owner.getId(), group.getId());

    // when
    ResponseEntity<String> response = getStream(meeting.getId(), "?ticket=" + ticket);

    // then
    assertError(response, 404, "MEETING_NOT_FOUND");
  }

  // ---- snapshot ----

  @Test
  @DisplayName("연결하면 첫 이벤트로 회차 상세(snapshot)를 받는다. myStatus 는 연결한 사용자 기준이고 참석 행에 version 이 있다")
  void connect_validTicket_sendsSnapshotFirst() throws Exception {
    // when
    SseTestClient client = open(meeting.getId(), ticket(member, meeting.getId()));

    // then
    assertThat(client.status()).isEqualTo(200);
    Event first = client.next();
    assertThat(first.name()).isEqualTo("snapshot");
    JsonNode snapshot = json(first.data());
    assertThat(snapshot.get("id").asLong()).isEqualTo(meeting.getId());
    assertThat(snapshot.get("status").asString()).isEqualTo("SCHEDULED");
    assertThat(snapshot.get("myStatus").asString()).isEqualTo("READY");
    assertThat(snapshot.get("attendances")).hasSize(2);
    assertThat(snapshot.get("attendances").get(0).get("version").asLong()).isZero();
    assertThat(hub.connectionCount(meeting.getId())).isEqualTo(1);
  }

  @Test
  @DisplayName("출발한 뒤 연결하면 snapshot 의 그 참석 행 version 은 출발 이벤트와 같은 1 이다")
  void connect_afterDepart_snapshotHasCommittedVersion() throws Exception {
    // given
    clock.setInstant(BUTTON_OPEN);
    post(member, "/api/v1/meetings/" + meeting.getId() + "/depart", "");

    // when
    SseTestClient client = open(meeting.getId(), ticket(owner, meeting.getId()));

    // then
    JsonNode attendances = json(client.next().data()).get("attendances");
    JsonNode memberRow = attendances.get(1);
    assertThat(memberRow.get("userId").asLong()).isEqualTo(member.getId());
    assertThat(memberRow.get("status").asString()).isEqualTo("MOVING");
    assertThat(memberRow.get("version").asLong()).isEqualTo(1L);
    assertThat(attendances.get(0).get("version").asLong()).isZero();
  }

  @Test
  @DisplayName("이미 끝난(CLOSED) 회차에 연결하면 snapshot 만 받고 서버가 스트림을 닫는다")
  void connect_closedMeeting_sendsSnapshotAndEnds() throws Exception {
    // given
    clock.setInstant(ABSENT_FROM);
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);

    // when
    SseTestClient client = open(meeting.getId(), ticket(member, meeting.getId()));

    // then
    Event first = client.next();
    assertThat(first.name()).isEqualTo("snapshot");
    assertThat(json(first.data()).get("status").asString()).isEqualTo("CLOSED");
    assertThat(client.next()).isEqualTo(SseTestClient.END);
    assertThat(hub.connectionCount(meeting.getId())).isZero();
  }

  // ---- 참석 상태 이벤트 ----

  @Test
  @DisplayName("다른 멤버가 출발하면 그 참석 행이 MOVING 으로, snapshot 보다 큰 version 으로 온다")
  void depart_otherMember_sendsAttendanceEvent() throws Exception {
    // given
    clock.setInstant(BUTTON_OPEN);
    SseTestClient client = connected(owner, meeting);

    // when
    ResponseEntity<String> response =
        post(member, "/api/v1/meetings/" + meeting.getId() + "/depart", "");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    Event event = client.next();
    assertThat(event.name()).isEqualTo("attendance");
    JsonNode data = json(event.data());
    assertThat(data.get("userId").asLong()).isEqualTo(member.getId());
    assertThat(data.get("status").asString()).isEqualTo("MOVING");
    assertThat(Instant.parse(data.get("departedAt").asString())).isEqualTo(BUTTON_OPEN);
    assertThat(data.get("version").asLong()).isEqualTo(1L);
  }

  @Test
  @DisplayName("도착하면 ARRIVED 와 도착 시각이 온다")
  void arrive_sendsArrivedEvent() throws Exception {
    // given
    clock.setInstant(BUTTON_OPEN);
    SseTestClient client = connected(owner, meeting);

    // when
    post(
        member,
        "/api/v1/meetings/" + meeting.getId() + "/arrive",
        "{\"latitude\":" + PLACE_LAT + ",\"longitude\":" + PLACE_LNG + "}");

    // then
    JsonNode data = json(client.next().data());
    assertThat(data.get("status").asString()).isEqualTo("ARRIVED");
    assertThat(Instant.parse(data.get("arrivedAt").asString())).isEqualTo(BUTTON_OPEN);
  }

  @Test
  @DisplayName("거절된 도착(반경 밖)은 이벤트를 보내지 않는다")
  void arrive_rejected_sendsNoEvent() throws Exception {
    // given
    clock.setInstant(BUTTON_OPEN);
    SseTestClient client = connected(owner, meeting);

    // when
    ResponseEntity<String> response =
        post(
            member,
            "/api/v1/meetings/" + meeting.getId() + "/arrive",
            "{\"latitude\":" + FAR_LAT + ",\"longitude\":" + PLACE_LNG + "}");
    sendMarker(meeting.getId(), member.getId());

    // then
    assertError(response, 400, "ARRIVE_TOO_FAR");
    assertMarker(client.next());
  }

  @Test
  @DisplayName("빠지기를 승인하면 그 멤버의 참석 행이 EXCUSED 로 온다")
  void approveExcuse_sendsExcusedEvent() throws Exception {
    // given
    Long requestId =
        excuseRequestService.request(member.getId(), meeting.getId(), "출장").id();
    SseTestClient client = connected(owner, meeting);

    // when
    excuseRequestService.approve(owner.getId(), requestId);

    // then
    JsonNode data = json(client.next().data());
    assertThat(data.get("userId").asLong()).isEqualTo(member.getId());
    assertThat(data.get("status").asString()).isEqualTo("EXCUSED");
  }

  @Test
  @DisplayName("다른 회차의 이벤트는 받지 않는다")
  void otherMeetingChange_notReceived() throws Exception {
    // given
    clock.setInstant(BUTTON_OPEN);
    SseTestClient client = connected(member, meeting);

    // when
    post(owner, "/api/v1/meetings/" + otherMeeting.getId() + "/depart", "");
    sendMarker(meeting.getId(), member.getId());

    // then
    assertMarker(client.next());
  }

  @Test
  @DisplayName("Redis 로 이벤트를 보내지 못해도 출발은 성공하고 저장된다")
  void depart_redisPublishFails_stillSucceeds() {
    // given
    clock.setInstant(BUTTON_OPEN);
    doThrow(new RedisConnectionFailureException("down"))
        .when(redis)
        .convertAndSend(eq(MeetingEventRelay.CHANNEL), anyString());

    // when
    ResponseEntity<String> response =
        post(member, "/api/v1/meetings/" + meeting.getId() + "/depart", "");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(json(response.getBody()).get("status").asString()).isEqualTo("MOVING");
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(redis, timeout(5_000)).convertAndSend(eq(MeetingEventRelay.CHANNEL), sent.capture());
    MeetingEventMessage message =
        objectMapper.readValue(sent.getValue(), MeetingEventMessage.class);
    assertThat(message.type()).isEqualTo(MeetingEventMessage.Type.ATTENDANCE);
    assertThat(message.meetingId()).isEqualTo(meeting.getId());
    assertThat(message.attendance().userId()).isEqualTo(member.getId());
    assertThat(message.attendance().status()).isEqualTo(AttendanceStatus.MOVING);
    assertThat(
            attendanceRepository
                .findWithUserByMeetingIdAndUserId(meeting.getId(), member.getId())
                .orElseThrow()
                .getStatus()
                .name())
        .isEqualTo("MOVING");
  }

  // ---- 스케줄러 ----

  @Test
  @DisplayName("스케줄러: 유예 뒤 회차 시작(ONGOING)과 LATE, 결석 시각에 ABSENT 와 CLOSED 가 차례로 오고 서버가 스트림을 닫는다")
  void scheduler_lateThenAbsent_sendsEventsInOrderAndEnds() throws Exception {
    // given: 멤버는 먼저 도착해 스케줄러가 바꾸지 않는다.
    clock.setInstant(BUTTON_OPEN);
    post(
        member,
        "/api/v1/meetings/" + meeting.getId() + "/arrive",
        "{\"latitude\":" + PLACE_LAT + ",\"longitude\":" + PLACE_LNG + "}");
    SseTestClient client = connected(member, meeting);

    // when: 유예 뒤
    clock.setInstant(AFTER_GRACE);
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);

    // then
    Event started = client.next();
    assertThat(started.name()).isEqualTo("meeting");
    assertThat(json(started.data()).get("status").asString()).isEqualTo("ONGOING");
    JsonNode late = json(client.next().data());
    assertThat(late.get("userId").asLong()).isEqualTo(owner.getId());
    assertThat(late.get("status").asString()).isEqualTo("LATE");

    // when: 결석 시각
    clock.setInstant(ABSENT_FROM);
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);

    // then
    JsonNode absent = json(client.next().data());
    assertThat(absent.get("userId").asLong()).isEqualTo(owner.getId());
    assertThat(absent.get("status").asString()).isEqualTo("ABSENT");
    Event closed = client.next();
    assertThat(closed.name()).isEqualTo("meeting");
    assertThat(json(closed.data()).get("status").asString()).isEqualTo("CLOSED");
    assertThat(client.next()).isEqualTo(SseTestClient.END);
    assertThat(hub.connectionCount(meeting.getId())).isZero();
  }

  @Test
  @DisplayName("스케줄러가 바꾼 것이 없으면(같은 시각에 다시 실행) 이벤트를 보내지 않는다")
  void scheduler_noChange_sendsNoEvent() throws Exception {
    // given
    clock.setInstant(AFTER_GRACE);
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);
    SseTestClient client = connected(member, meeting);

    // when
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);
    sendMarker(meeting.getId(), member.getId());

    // then
    assertMarker(client.next());
  }

  @Test
  @DisplayName("스케줄러 처리가 롤백되면 그 안에서 바꾼 상태의 이벤트는 나가지 않는다")
  void scheduler_rolledBack_sendsNoEvent() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);
    doThrow(new IllegalStateException("부과 실패"))
        .when(fineChargeService)
        .chargeConfirmed(any(), any());
    clock.setInstant(AFTER_GRACE);

    // when
    assertThatThrownBy(() -> attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE))
        .isInstanceOf(IllegalStateException.class);
    sendMarker(meeting.getId(), member.getId());

    // then
    assertMarker(client.next());
    assertThat(attendanceRepository.findAll())
        .extracting(a -> a.getStatus().name())
        .containsOnly("READY");
  }

  @Test
  @DisplayName("다른 회차가 CLOSED 되어도 내 스트림은 닫히지 않고 그 이벤트를 받지 않는다")
  void otherMeetingClosed_streamStaysOpen() throws Exception {
    // given
    SseTestClient client = connected(owner, meeting);
    clock.setInstant(ABSENT_FROM);

    // when
    attendanceDeadlineService.process(otherMeeting.getId(), ABSENT_FROM);
    sendMarker(meeting.getId(), member.getId());

    // then
    assertMarker(client.next());
    assertThat(hub.connectionCount(meeting.getId())).isEqualTo(1);
  }

  // ---- resync ----

  @Test
  @DisplayName("그룹 이름을 바꾸면 그 그룹 회차의 연결에 resync 를 보내고 서버가 스트림을 닫는다")
  void renameGroup_sendsResyncAndEnds() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);

    // when
    meetingGroupService.update(
        owner.getId(), group.getId(), UpdateMeetingGroupRequest.nameOnly("새 이름"));

    // then
    Event event = client.next();
    assertThat(event.name()).isEqualTo("resync");
    assertThat(json(event.data()).get("meetingId").asLong()).isEqualTo(meeting.getId());
    assertThat(client.next()).isEqualTo(SseTestClient.END);
  }

  @Test
  @DisplayName("이름 없이 규칙만 바꿔도 resync 를 보내고 서버가 스트림을 닫는다")
  void updateRulesOnly_sendsResyncAndEnds() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);
    UpdateMeetingGroupRequest graceOnly =
        new UpdateMeetingGroupRequest(null, null, null, null, 10, null, null, null, null, null);

    // when
    meetingGroupService.update(owner.getId(), group.getId(), graceOnly);

    // then
    assertThat(client.next().name()).isEqualTo("resync");
    assertThat(client.next()).isEqualTo(SseTestClient.END);
  }

  @Test
  @DisplayName("다른 그룹이 바뀌면 resync 를 받지 않는다")
  void renameOtherGroup_noResync() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);
    Long otherGroupId = otherMeeting.getGroup().getId();

    // when
    meetingGroupService.update(
        owner.getId(), otherGroupId, UpdateMeetingGroupRequest.nameOnly("새 이름"));
    sendMarker(meeting.getId(), member.getId());

    // then
    assertMarker(client.next());
  }

  @Test
  @DisplayName("멤버가 그룹을 나가면 resync 를 보낸다")
  void leaveGroup_sendsResync() throws Exception {
    // given
    SseTestClient client = connected(owner, meeting);

    // when
    groupMemberService.leave(member.getId(), group.getId());

    // then
    assertThat(client.next().name()).isEqualTo("resync");
  }

  @Test
  @DisplayName("새 멤버가 참여하면 resync 를 보낸다")
  void joinGroup_sendsResync() throws Exception {
    // given
    String code = groupMemberService.issueInviteCode(owner.getId(), group.getId()).code();
    SseTestClient client = connected(owner, meeting);

    // when
    groupMemberService.join(outsider.getId(), code);

    // then
    assertThat(client.next().name()).isEqualTo("resync");
  }

  @Test
  @DisplayName("그룹을 삭제하면 resync 를 보낸다")
  void deleteGroup_sendsResync() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);

    // when
    meetingGroupService.delete(owner.getId(), group.getId());

    // then
    assertThat(client.next().name()).isEqualTo("resync");
  }

  // ---- 인스턴스 사이, 하트비트 ----

  @Test
  @DisplayName("다른 인스턴스가 Redis 채널로 보낸 이벤트도 이 인스턴스의 연결로 전달된다")
  void messageFromOtherInstance_isDelivered() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);

    // when
    sendRawMarker(meeting.getId(), owner.getId());

    // then
    Event event = client.next();
    assertMarker(event);
    assertThat(json(event.data()).get("userId").asLong()).isEqualTo(owner.getId());
  }

  @Test
  @DisplayName("읽을 수 없는 Redis 메시지는 버리고 다음 이벤트는 그대로 전달한다")
  void malformedMessage_isIgnored() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);

    // when
    redis.convertAndSend(MeetingEventRelay.CHANNEL, "{not json");
    redis.convertAndSend(MeetingEventRelay.CHANNEL, "{\"meetingId\":" + meeting.getId() + "}");
    sendRawMarker(meeting.getId(), member.getId());

    // then
    assertMarker(client.next());
  }

  @Test
  @DisplayName("하트비트는 설정 간격(테스트 200ms)마다 저절로 SSE 주석 줄로 온다")
  void heartbeat_sentPeriodically_asCommentLine() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);

    // when, then: sendHeartbeats 를 직접 부르지 않는다.
    assertThat(client.nextHeartbeat().data()).isEqualTo("heartbeat");
    assertThat(client.nextHeartbeat().data()).isEqualTo("heartbeat");
  }

  @Test
  @DisplayName("클라이언트가 끊으면 다음 쓰기(하트비트)에서 연결을 목록에서 지운다")
  void clientDisconnect_connectionRemoved() throws Exception {
    // given
    SseTestClient client = connected(member, meeting);
    assertThat(hub.connectionCount(meeting.getId())).isEqualTo(1);

    // when
    client.close();

    // then: 끊김은 쓰기에서 드러나므로 하트비트 몇 번 안에 지워진다.
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (hub.connectionCount(meeting.getId()) > 0 && System.nanoTime() < deadline) {
      Thread.sleep(100);
    }
    assertThat(hub.connectionCount(meeting.getId())).isZero();
  }
}
