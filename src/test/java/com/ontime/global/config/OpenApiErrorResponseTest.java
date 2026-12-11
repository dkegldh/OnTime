package com.ontime.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.error.ErrorCode;
import com.ontime.global.error.ErrorResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code /v3/api-docs} 에 에러 응답 형식이 들어가는지 확인한다. 프론트엔드는 이 명세로 타입을 생성하므로, 스키마가 실제 응답({@link
 * ErrorResponse}, {@link ErrorCode}, 인증 실패 401 본문)과 어긋나면 실패해야 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OpenApiErrorResponseTest {

  private static final String ERROR_RESPONSE_REF = "#/components/schemas/ErrorResponse";
  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;

  private JsonNode apiDocs;

  @BeforeEach
  void setUp() throws Exception {
    MvcResult result = mockMvc.perform(get("/v3/api-docs")).andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    apiDocs = objectMapper.readTree(result.getResponse().getContentAsString());
  }

  private JsonNode schema(String name) {
    return apiDocs.path("components").path("schemas").path(name);
  }

  private static Set<String> fieldNames(JsonNode node) {
    return new TreeSet<>(node.propertyNames());
  }

  private static Set<String> textValues(JsonNode array) {
    Set<String> values = new TreeSet<>();
    array.forEach(v -> values.add(v.asString()));
    return values;
  }

  @Test
  @DisplayName("ErrorResponse 스키마의 필드는 ErrorResponse record 의 필드와 같고, 둘 다 필수다")
  void errorResponseSchema_matchesRecordFields_allRequired() {
    // given
    Set<String> recordFields =
        Arrays.stream(ErrorResponse.class.getRecordComponents())
            .map(c -> c.getName())
            .collect(Collectors.toCollection(TreeSet::new));

    // when
    JsonNode errorResponse = schema("ErrorResponse");

    // then
    assertThat(fieldNames(errorResponse.path("properties")))
        .isEqualTo(recordFields)
        .containsExactly("code", "message");
    assertThat(textValues(errorResponse.path("required"))).containsExactly("code", "message");
    assertThat(errorResponse.path("properties").path("message").path("type").asString())
        .isEqualTo("string");
  }

  @Test
  @DisplayName("ErrorResponse.code 는 ErrorCode 스키마를 참조하고, 그 enum 값은 ErrorCode 의 모든 이름과 같다")
  void errorCodeSchema_enumEqualsAllErrorCodeNames() {
    // given
    Set<String> errorCodeNames =
        Arrays.stream(ErrorCode.values())
            .map(ErrorCode::name)
            .collect(Collectors.toCollection(TreeSet::new));

    // when
    JsonNode codeProperty = schema("ErrorResponse").path("properties").path("code");
    JsonNode errorCode = schema("ErrorCode");

    // then
    assertThat(codeProperty.path("$ref").asString()).isEqualTo("#/components/schemas/ErrorCode");
    assertThat(errorCode.path("type").asString()).isEqualTo("string");
    assertThat(textValues(errorCode.path("enum")))
        .isEqualTo(errorCodeNames)
        .contains("UNAUTHORIZED", "VALIDATION_FAILED", "ARRIVE_TOO_FAR", "CONCURRENT_UPDATE");
  }

  @Test
  @DisplayName("ErrorCode 스키마 설명에 코드별 HTTP 상태와 기본 메시지가 있다")
  void errorCodeSchema_descriptionListsStatusAndMessage() {
    // when
    String description = schema("ErrorCode").path("description").asString();

    // then
    List<String> codeLines = description.lines().filter(l -> l.startsWith("- `")).toList();
    assertThat(codeLines)
        .hasSize(ErrorCode.values().length)
        .contains(
            "- `ARRIVE_TOO_FAR` (400): 약속 장소에서 너무 멀리 있어요.",
            "- `UNAUTHORIZED` (401): 로그인이 필요해요.",
            "- `CONCURRENT_UPDATE` (409): 다른 요청과 동시에 바뀌었어요. 다시 시도해 주세요.");
  }

  @Test
  @DisplayName("모든 operation 에 ErrorResponse 를 참조하는 default 응답이 있다")
  void everyOperation_hasDefaultErrorResponse() {
    // given
    List<String> missing = new ArrayList<>();
    int operations = 0;

    // when
    for (Map.Entry<String, JsonNode> path : apiDocs.path("paths").properties()) {
      for (Map.Entry<String, JsonNode> op : path.getValue().properties()) {
        if (!HTTP_METHODS.contains(op.getKey())) {
          continue;
        }
        operations++;
        String ref =
            op.getValue()
                .path("responses")
                .path("default")
                .path("content")
                .path("application/json")
                .path("schema")
                .path("$ref")
                .asString("");
        if (!ERROR_RESPONSE_REF.equals(ref)) {
          missing.add(op.getKey().toUpperCase() + " " + path.getKey());
        }
      }
    }

    // then
    assertThat(operations).isPositive();
    assertThat(missing).isEmpty();
  }

  @Test
  @DisplayName("default 에러 응답을 붙여도 기존 성공 응답은 그대로 남는다")
  void defaultErrorResponse_keepsSuccessResponse() {
    // when
    JsonNode responses =
        apiDocs.path("paths").path("/api/v1/meetings/{meetingId}/arrive").path("post").path("responses");

    // then
    assertThat(fieldNames(responses)).containsExactlyInAnyOrder("200", "default");
    assertThat(responses.path("200").path("content").isMissingNode()).isFalse();
  }

  @Test
  @DisplayName("default 에러 응답 설명에 같은 형식인 공통 에러(401, 404, 405, 415, 500)와 본문이 없는 406 예외가 적혀 있다")
  void defaultErrorResponse_descriptionMentionsCommonErrorsAnd406Exception() {
    // when
    String description =
        apiDocs
            .path("paths")
            .path("/api/v1/meetings/{meetingId}/arrive")
            .path("post")
            .path("responses")
            .path("default")
            .path("description")
            .asString();

    // then
    assertThat(description)
        .contains("401 UNAUTHORIZED", "404 NOT_FOUND", "405", "415", "500 INTERNAL_SERVER_ERROR")
        .contains("406 은 본문이 없어요");
  }

  @Test
  @DisplayName("토큰 없이 API 를 부른 401 응답 본문은 명세의 ErrorResponse 형식과 같다")
  void unauthorizedResponse_matchesErrorResponseSchema() throws Exception {
    // given
    Set<String> schemaFields = fieldNames(schema("ErrorResponse").path("properties"));
    Set<String> codes = textValues(schema("ErrorCode").path("enum"));

    // when
    MvcResult result = mockMvc.perform(post("/api/v1/meetings/1/arrive")).andReturn();
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());

    // then
    assertThat(result.getResponse().getStatus()).isEqualTo(401);
    assertThat(fieldNames(body)).isEqualTo(schemaFields);
    assertThat(body.path("code").asString()).isEqualTo("UNAUTHORIZED").isIn(codes);
    assertThat(body.path("message").isString()).isTrue();
    assertThat(body.path("message").asString()).isEqualTo("로그인이 필요해요.");
  }
}
