package com.ontime.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.support.DatabaseCleaner;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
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
@Import(TestcontainersConfiguration.class)
class OpenApiResponseSchemaTest {

  private static final String SCHEMA_REF_PREFIX = "#/components/schemas/";

  /**
   * 응답 스키마별 null 가능 필드 전체. 여기 없는 응답 필드는 null 이 오지 않는다. DB 에서 null 가능한 컬럼(프로필 이미지, 일회성
   * 그룹의 종료일·요일, MONEY 그룹의 벌칙 문구, 출발·도착·처리 시각, 원장의 사유·회차·참조 행)과 계산 결과(참석 행이 없는
   * {@code myStatus}, 마지막 페이지의 {@code nextCursor})다.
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
              Map.entry("MeetingDetailResponse", Set.of("penaltyText", "myStatus")),
              Map.entry("MeetingGroupResponse", Set.of("endDate", "daysOfWeek", "penaltyText")),
              Map.entry("MeetingGroupSummary", Set.of()),
              Map.entry("MeetingSummary", Set.of("myStatus")),
              Map.entry("MemberFineSummary", Set.of("profileImageUrl")),
              Map.entry("UserResponse", Set.of("profileImageUrl"))));

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private UserRepository userRepository;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private JdbcTemplate jdbcTemplate;

  private JsonNode apiDocs;

  @BeforeEach
  void setUp() throws Exception {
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
            if (name != null) {
              queue.add(name);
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
    assertThat(responseSchemaNames()).isEqualTo(EXPECTED_NULLABLE.keySet());
  }

  @Test
  @DisplayName("응답 스키마는 모든 필드가 required 다 (응답은 null 이어도 필드를 빠뜨리지 않는다)")
  void responseSchemas_allPropertiesRequired() {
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
    Map<String, Set<String>> actual = new TreeMap<>();
    for (String name : responseSchemaNames()) {
      actual.put(name, nullableFields(name));
    }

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
  @DisplayName("요청 스키마는 바꾸지 않는다: Bean Validation 으로 정한 필수 필드만 required 다")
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
}
