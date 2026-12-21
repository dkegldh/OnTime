package com.ontime.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
import com.ontime.meeting.domain.ExcuseRequest;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.ExcuseRequestRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.place.dto.PlaceResponse;
import com.ontime.place.service.PlaceSearchCache;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code /v3/api-docs} 의 응답 스키마가 실제 응답과 같은 모양인지 확인한다. 프론트엔드는 이 명세로 타입을 만들므로, 항상 오는
 * 필드는 필수로, null 이 올 수 있는 필드만 null 가능으로 나와야 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class OpenApiResponseSchemaTest {

  private static final String SCHEMA_REF_PREFIX = "#/components/schemas/";

  /**
   * 응답 스키마별 null 가능 필드 전체. 여기 없는 응답 필드는 null 이 오지 않는다. DB 에서 null 가능한 컬럼(프로필 이미지, 일회성
   * 그룹의 종료일·요일, MONEY 그룹의 벌칙 문구, 출발·도착·처리 시각, 원장의 사유·회차·참조 행)과 계산 결과(참석 행이 없는
   * {@code myStatus}, 마지막 페이지의 {@code nextCursor}, 시작 전 회차가 없는 그룹의 다음 회차)와 외부 제공자가 주지 않은 값(장소 주소)이다.
   */
  private static final Map<String, Set<String>> EXPECTED_NULLABLE =
      new TreeMap<>(
          Map.ofEntries(
              Map.entry("AccessTokenResponse", Set.of()),
              Map.entry(
                  "AttendanceResponse", Set.of("profileImageUrl", "departedAt", "arrivedAt")),
              Map.entry("CursorResponseExcuseRequestResponse", Set.of("nextCursor")),
              Map.entry("CursorResponseFineLedgerItem", Set.of("nextCursor")),
              Map.entry("CursorResponseGroupMemberSummary", Set.of("nextCursor")),
              Map.entry("CursorResponseMeetingGroupSummary", Set.of("nextCursor")),
              Map.entry("CursorResponseMeetingSummary", Set.of("nextCursor")),
              Map.entry(
                  "ExcuseRequestResponse", Set.of("profileImageUrl", "reason", "decidedAt")),
              Map.entry(
                  "FineLedgerItem", Set.of("reason", "meetingId", "meetingAt", "refLedgerId")),
              Map.entry("FineSummaryResponse", Set.of("penaltyText")),
              Map.entry("GroupMemberSummary", Set.of("profileImageUrl")),
              Map.entry("InviteCodeResponse", Set.of()),
              Map.entry("MeetingAttendanceResponse", Set.of("profileImageUrl", "departedAt", "arrivedAt")),
              Map.entry("MeetingDetailResponse", Set.of("penaltyText", "myStatus")),
              Map.entry("MeetingEventTicketResponse", Set.of()),
              Map.entry("MeetingGroupResponse", Set.of("endDate", "daysOfWeek", "penaltyText")),
              Map.entry("MeetingGroupSummary", Set.of("nextMeetingId", "nextMeetingAt")),
              Map.entry("MeetingSummary", Set.of("myStatus")),
              Map.entry("MemberFineSummary", Set.of("profileImageUrl")),
              Map.entry("PlaceResponse", Set.of("address")),
              Map.entry("PlaceSearchResponse", Set.of()),
              Map.entry("UserResponse", Set.of("profileImageUrl"))));

  /** 요청 본문 스키마. Bean Validation 으로 필수 여부가 정해지고 이 표시의 대상이 아니다. */
  private static final Set<String> REQUEST_SCHEMAS =
      Set.of(
          "ArriveRequest",
          "ChangeNicknameRequest",
          "CreateExcuseRequest",
          "CreateMeetingGroupRequest",
          "JoinGroupRequest",
          "LoginCodeRequest",
          "RecordPaymentRequest",
          "UpdateMeetingGroupRequest");

  private static final Set<String> ERROR_SCHEMAS = Set.of("ErrorResponse", "ErrorCode");

  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  @Autowired private MockMvc mockMvc;
  @Autowired private MutableClock clock;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private UserRepository userRepository;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private ExcuseRequestRepository excuseRequestRepository;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private PlaceSearchCache placeSearchCache;

  private JsonNode apiDocs;

  @BeforeEach
  void setUp() throws Exception {
    clock.setInstant(MutableClockConfig.NOW);
    MvcResult result = mockMvc.perform(get("/v3/api-docs")).andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    apiDocs = objectMapper.readTree(result.getResponse().getContentAsString());
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private JsonNode schemas() {
    return apiDocs.path("components").path("schemas");
  }

  private static String refName(JsonNode schema) {
    String ref = schema.path("$ref").asString(null);
    return ref != null && ref.startsWith(SCHEMA_REF_PREFIX)
        ? ref.substring(SCHEMA_REF_PREFIX.length())
        : null;
  }

  /** 2xx 응답 본문에서 시작해 필드의 {@code $ref} 와 배열 항목의 {@code $ref} 로 이어지는 스키마 전부. */
  private Set<String> responseSchemaNames() {
    Deque<String> queue = new ArrayDeque<>();
    for (JsonNode pathItem : apiDocs.path("paths")) {
      for (JsonNode operation : pathItem) {
        for (Map.Entry<String, JsonNode> response : operation.path("responses").properties()) {
          if (!response.getKey().startsWith("2")) {
            continue;
          }
          for (JsonNode mediaType : response.getValue().path("content")) {
            String name = refName(mediaType.path("schema"));
            String item = refName(mediaType.path("schema").path("items"));
            if (name != null) {
              queue.add(name);
            }
            if (item != null) {
              queue.add(item);
            }
          }
        }
      }
    }
    Set<String> found = new TreeSet<>();
    while (!queue.isEmpty()) {
      String name = queue.poll();
      if (!found.add(name)) {
        continue;
      }
      for (JsonNode property : schemas().path(name).path("properties")) {
        String direct = refName(property);
        String item = refName(property.path("items"));
        if (direct != null) {
          queue.add(direct);
        }
        if (item != null) {
          queue.add(item);
        }
      }
    }
    return found;
  }

  private static boolean allowsNull(JsonNode property) {
    JsonNode type = property.path("type");
    if (type.isArray()) {
      for (JsonNode t : type) {
        if ("null".equals(t.asString())) {
          return true;
        }
      }
    }
    return false;
  }

  private Set<String> nullableFields(String schemaName) {
    Set<String> nullable = new TreeSet<>();
    for (Map.Entry<String, JsonNode> property :
        schemas().path(schemaName).path("properties").properties()) {
      if (allowsNull(property.getValue())) {
        nullable.add(property.getKey());
      }
    }
    return nullable;
  }

  private Set<String> textValues(JsonNode array) {
    Set<String> values = new TreeSet<>();
    array.forEach(v -> values.add(v.asString()));
    return values;
  }

  @Test
  @DisplayName("응답 스키마 목록은 기대 목록과 같다 (새 응답 DTO 를 만들면 이 테스트에 null 가능 필드를 적어야 한다)")
  void responseSchemas_matchExpectedList() {
    // when
    Set<String> names = responseSchemaNames();

    // then
    assertThat(names).isEqualTo(EXPECTED_NULLABLE.keySet());
  }

  @Test
  @DisplayName("명세의 모든 스키마는 응답·요청·에러 중 정확히 하나로 분류된다 (응답 탐색이 놓친 스키마가 없다)")
  void componentSchemas_eachClassifiedAsResponseRequestOrError() {
    // when
    Set<String> all = new TreeSet<>(schemas().propertyNames());

    // then
    Set<String> classified = new TreeSet<>(EXPECTED_NULLABLE.keySet());
    classified.addAll(REQUEST_SCHEMAS);
    classified.addAll(ERROR_SCHEMAS);
    assertThat(all).isEqualTo(classified);
    assertThat(EXPECTED_NULLABLE.keySet()).doesNotContainAnyElementsOf(REQUEST_SCHEMAS);
  }

  @Test
  @DisplayName("UserResponse 는 세 필드가 모두 required 이고 profileImageUrl 만 [string, null] 이다")
  void userResponseSchema_requiredAllFields_onlyProfileImageUrlNullable() {
    // when
    JsonNode user = schemas().path("UserResponse");

    // then
    assertThat(textValues(user.path("required")))
        .containsExactlyInAnyOrder("id", "nickname", "profileImageUrl");
    assertThat(user.path("properties").path("profileImageUrl").path("type").valueStream())
        .map(JsonNode::asString)
        .containsExactly("string", "null");
    assertThat(user.path("properties").path("nickname").path("type").asString())
        .isEqualTo("string");
  }

  @Test
  @DisplayName("응답 스키마는 모든 필드가 required 다 (응답은 null 이어도 필드를 빠뜨리지 않는다)")
  void responseSchemas_allPropertiesRequired() {
    // when & then
    for (String name : responseSchemaNames()) {
      JsonNode schema = schemas().path(name);
      Set<String> properties = new TreeSet<>(schema.path("properties").propertyNames());

      assertThat(properties).as(name + " 필드").isNotEmpty();
      assertThat(textValues(schema.path("required"))).as(name + " required").isEqualTo(properties);
    }
  }

  @Test
  @DisplayName("응답 스키마에서 null 가능한 필드는 정확히 기대 목록의 필드뿐이다")
  void responseSchemas_nullableFieldsMatchExpected() {
    // when
    Map<String, Set<String>> actual = new TreeMap<>();
    for (String name : responseSchemaNames()) {
      actual.put(name, nullableFields(name));
    }

    // then
    assertThat(actual).isEqualTo(EXPECTED_NULLABLE);
  }

  @Test
  @DisplayName("null 가능한 enum 필드는 값 목록에도 null 이 있고, 같은 enum 의 null 불가 필드는 그대로다")
  void nullableEnum_includesNullValue_nonNullableUntouched() {
    // when
    JsonNode myStatus = schemas().path("MeetingDetailResponse").path("properties").path("myStatus");
    JsonNode status = schemas().path("AttendanceResponse").path("properties").path("status");

    // then
    assertThat(myStatus.path("enum").valueStream().anyMatch(JsonNode::isNull)).isTrue();
    assertThat(myStatus.path("enum").valueStream().filter(v -> !v.isNull()).map(JsonNode::asString))
        .containsExactly("READY", "MOVING", "ARRIVED", "LATE", "LATE_ARRIVED", "ABSENT", "EXCUSED");
    assertThat(status.path("type").asString()).isEqualTo("string");
    assertThat(status.path("enum").valueStream().anyMatch(JsonNode::isNull)).isFalse();
  }

  @Test
  @DisplayName("null 가능한 배열 필드는 type 에 null 이 붙고 항목 스키마는 그대로다")
  void nullableArray_typeIncludesNull_itemsUnchanged() {
    // when
    JsonNode daysOfWeek =
        schemas().path("MeetingGroupResponse").path("properties").path("daysOfWeek");

    // then
    assertThat(textValues(daysOfWeek.path("type"))).containsExactlyInAnyOrder("array", "null");
    assertThat(daysOfWeek.path("items").path("type").asString()).isEqualTo("string");
  }

  @Test
  @DisplayName("요청 스키마는 바꾸지 않는다: 요청 DTO 에 정한 필수 필드만 required 다")
  void requestSchemas_untouched() {
    // when
    JsonNode create = schemas().path("CreateMeetingGroupRequest");
    JsonNode update = schemas().path("UpdateMeetingGroupRequest");

    // then
    assertThat(textValues(create.path("required")))
        .contains("name", "startDate")
        .doesNotContain("endDate", "daysOfWeek", "penaltyText", "fineAmount", "type");
    assertThat(update.has("required")).isFalse();
    assertThat(nullableFields("CreateMeetingGroupRequest")).isEmpty();
    // 닉네임 변경은 Bean Validation 없이 도메인이 검사하지만 명세에는 필수로 표시한다(@Schema)
    assertThat(textValues(schemas().path("ChangeNicknameRequest").path("required")))
        .containsExactly("nickname");
  }

  @Test
  @DisplayName("실제 응답도 null 인 필드를 빠뜨리지 않고 null 로 보낸다 (프로필 이미지가 없는 내 정보)")
  void actualResponse_nullFieldPresentAsNull() throws Exception {
    // given
    User user = userRepository.save(User.create("닉네임"));

    // when
    String body =
        mockMvc
            .perform(
                get("/api/v1/users/me")
                    .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwtProvider.issue(user.getId()).token()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    JsonNode json = objectMapper.readTree(body);

    // then
    assertThat(List.copyOf(json.propertyNames()))
        .containsExactlyInAnyOrder("id", "nickname", "profileImageUrl");
    assertThat(json.get("profileImageUrl").isNull()).isTrue();
  }

  // ---- 실제 응답과 명세 대조 ----

  private JsonNode getJson(String uri, User user) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                get(uri)
                    .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwtProvider.issue(user.getId()).token()))
            .andReturn();
    assertThat(result.getResponse().getStatus()).as(uri).isEqualTo(200);
    return objectMapper.readTree(result.getResponse().getContentAsString());
  }

  private JsonNode postJson(String uri, User user, String body, int status) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post(uri)
                    .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwtProvider.issue(user.getId()).token())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(body))
            .andReturn();
    assertThat(result.getResponse().getStatus()).as(uri).isEqualTo(status);
    return objectMapper.readTree(result.getResponse().getContentAsString());
  }

  /**
   * 응답 JSON 을 스키마와 나란히 따라가며 값이 null 인 필드를 {@code 스키마.필드} 로 모은다. 명세에 없는 필드가 오면
   * 실패한다.
   */
  private void collectNulls(JsonNode json, String schemaName, Set<String> nulls) {
    JsonNode properties = schemas().path(schemaName).path("properties");
    for (Map.Entry<String, JsonNode> field : json.properties()) {
      JsonNode property = properties.path(field.getKey());
      assertThat(property.isMissingNode())
          .as(schemaName + "." + field.getKey() + " 가 명세에 있다")
          .isFalse();
      JsonNode value = field.getValue();
      if (value.isNull()) {
        nulls.add(schemaName + "." + field.getKey());
      } else if (value.isObject() && refName(property) != null) {
        collectNulls(value, refName(property), nulls);
      } else if (value.isArray() && refName(property.path("items")) != null) {
        for (JsonNode item : value) {
          collectNulls(item, refName(property.path("items")), nulls);
        }
      }
    }
  }

  private static Set<String> flatten(Map<String, Set<String>> bySchema) {
    Set<String> flat = new TreeSet<>();
    bySchema.forEach((schema, fields) -> fields.forEach(f -> flat.add(schema + "." + f)));
    return flat;
  }

  @Test
  @DisplayName("실제 응답에서 null 로 온 필드는 모두 명세에서 null 가능이고, null 가능으로 적은 필드는 모두 실제로 null 이 온다")
  void actualResponses_nullFieldsMatchDeclaredNullable() throws Exception {
    // given: null 이 가장 많이 나오는 상태
    //   일회성 MONEY 그룹(종료일·요일·벌칙 문구 없음), 프로필 이미지 없는 사용자,
    //   방장은 참석 행 없음(myStatus), 멤버는 READY(출발·도착 시각 없음) + 사유 없는 PENDING 빠지기 신청,
    //   회차 없는 PAYMENT 원장 행(사유·회차·참조 행 없음), 모든 목록은 한 페이지(nextCursor 없음),
    //   회차가 없는 그룹(그룹 목록의 다음 회차 없음), 주소가 없는 장소 검색 결과(외부를 부르지 않도록 캐시에 넣어 둠)
    User owner = userRepository.save(User.create("방장"));
    User member = userRepository.save(User.create("멤버"));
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
    Attendance attendance = attendanceRepository.save(Attendance.ready(meeting, member));
    excuseRequestRepository.save(ExcuseRequest.request(attendance, null, MutableClockConfig.NOW));
    fineLedgerRepository.save(FineLedger.payment(group, member, 1000, MutableClockConfig.NOW));
    MeetingGroup noMeetingGroup =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "회차 없는 모임",
                Place.of("강남역", LAT, LNG),
                LocalDate.of(2026, 12, 4),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(noMeetingGroup, owner));
    String groupPath = "/api/v1/meeting-groups/" + group.getId();
    placeSearchCache.put("gangnam", List.of(new PlaceResponse("강남역", null, LAT, LNG)));

    // when
    Set<String> nulls = new TreeSet<>();
    collectNulls(getJson("/api/v1/users/me", owner), "UserResponse", nulls);
    collectNulls(
        getJson("/api/v1/meeting-groups", owner), "CursorResponseMeetingGroupSummary", nulls);
    collectNulls(getJson(groupPath, owner), "MeetingGroupResponse", nulls);
    collectNulls(
        getJson(groupPath + "/members", owner), "CursorResponseGroupMemberSummary", nulls);
    collectNulls(getJson(groupPath + "/meetings", owner), "CursorResponseMeetingSummary", nulls);
    collectNulls(
        getJson("/api/v1/meetings/" + meeting.getId(), owner), "MeetingDetailResponse", nulls);
    collectNulls(
        getJson(groupPath + "/excuse-requests", owner),
        "CursorResponseExcuseRequestResponse",
        nulls);
    collectNulls(getJson(groupPath + "/fine-summary", owner), "FineSummaryResponse", nulls);
    collectNulls(
        getJson(groupPath + "/fine-ledger", owner), "CursorResponseFineLedgerItem", nulls);
    collectNulls(getJson("/api/v1/places?query=gangnam", owner), "PlaceSearchResponse", nulls);
    String meetingPath = "/api/v1/meetings/" + meeting.getId();
    collectNulls(
        postJson(meetingPath + "/event-tickets", member, "", 201),
        "MeetingEventTicketResponse",
        nulls);
    //   출발/도착 응답(AttendanceResponse): 출발만 한 멤버(도착 시각 없음), 출발 없이 도착한 멤버(출발 시각 없음).
    //   상세를 읽은 뒤에 바꿔 위의 READY 행 null 은 그대로 본다.
    User arriver = userRepository.save(User.create("도착"));
    groupMemberRepository.save(GroupMember.member(group, arriver));
    attendanceRepository.save(Attendance.ready(meeting, arriver));
    clock.setInstant(Instant.parse("2026-12-04T09:30:00Z"));
    collectNulls(postJson(meetingPath + "/depart", member, "", 200), "AttendanceResponse", nulls);
    collectNulls(
        postJson(
            meetingPath + "/arrive",
            arriver,
            "{\"latitude\":" + LAT + ",\"longitude\":" + LNG + "}",
            200),
        "AttendanceResponse",
        nulls);

    // then
    assertThat(nulls).isEqualTo(flatten(EXPECTED_NULLABLE));
  }
}
