package com.ontime.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

/** 지금 명세에는 나오지 않는 모양(배열 본문, 막아야 하는 경우)을 손으로 만든 명세로 확인한다. */
class ResponseSchemaCustomizerTest {

  private static final String REF = "#/components/schemas/";

  record Child(String value) {}

  record WithNullableRef(@Nullable Child child) {}

  record Plain(String name, @Nullable String memo) {}

  record OtherPlain(Long id) {}

  @SuppressWarnings("unused")
  static class Handlers {
    WithNullableRef withNullableRef() {
      return null;
    }

    Plain plain() {
      return null;
    }

    List<Plain> plainList() {
      return null;
    }

    OtherPlain otherPlain() {
      return null;
    }

    Plain[] plainArray() {
      return null;
    }
  }

  private final ResponseSchemaCustomizer customizer = new ResponseSchemaCustomizer();

  private static HandlerMethod handler(String name) throws NoSuchMethodException {
    return new HandlerMethod(new Handlers(), Handlers.class.getDeclaredMethod(name));
  }

  private static Schema<?> ref(String name) {
    return new Schema<>().$ref(REF + name);
  }

  private static Operation operationReturning(Schema<?> body) {
    return new Operation()
        .responses(
            new ApiResponses()
                .addApiResponse(
                    "200",
                    new ApiResponse()
                        .content(new Content().addMediaType("*/*", new MediaType().schema(body)))));
  }

  /** {@code type} 만 있고 {@code types} 는 비어 있는 단일 타입 프로퍼티. */
  private static Schema<?> singleType(String type) {
    Schema<?> schema = new Schema<>();
    schema.setType(type);
    return schema;
  }

  private static OpenAPI openApi(Map<String, Schema> schemas) {
    return new OpenAPI().components(new Components().schemas(schemas));
  }

  private static Schema<?> object(Map<String, Schema> properties) {
    Schema<?> schema = new Schema<>();
    schema.setProperties(new LinkedHashMap<>(properties));
    return schema;
  }

  @Test
  @DisplayName("null 가능한 필드가 $ref 면 조용히 넘기지 않고 스키마.필드 를 담아 실패한다")
  void customise_nullableRefComponent_throwsIllegalState() throws Exception {
    // given
    customizer.customize(operationReturning(ref("WithNullableRef")), handler("withNullableRef"));
    Map<String, Schema> schemas = new LinkedHashMap<>();
    schemas.put("WithNullableRef", object(Map.of("child", ref("Child"))));
    schemas.put("Child", object(Map.of("value", singleType("string"))));

    // when & then
    assertThatThrownBy(() -> customizer.customise(openApi(schemas)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("WithNullableRef.child");
  }

  @Test
  @DisplayName("type 하나만 있는 프로퍼티는 원래 타입을 지키고 null 을 더해 [string, null] 이 된다")
  void customise_nullableComponentWithSingleType_addsNullKeepingType() throws Exception {
    // given
    customizer.customize(operationReturning(ref("Plain")), handler("plain"));
    Map<String, Schema> schemas = new LinkedHashMap<>();
    schemas.put(
        "Plain", object(Map.of("name", singleType("string"), "memo", singleType("string"))));

    // when
    customizer.customise(openApi(schemas));

    // then
    Schema<?> plain = schemas.get("Plain");
    assertThat(plain.getRequired()).containsExactlyInAnyOrder("name", "memo");
    assertThat(((Schema<?>) plain.getProperties().get("memo")).getTypes())
        .containsExactly("string", "null");
    assertThat(((Schema<?>) plain.getProperties().get("name")).getTypes()).isNull();
  }

  @Test
  @DisplayName("본문이 List<X> 배열이면 항목 스키마 X 를 표시한다")
  void customise_listBody_marksItemSchema() throws Exception {
    // given
    customizer.customize(
        operationReturning(new ArraySchema().items(ref("Plain"))), handler("plainList"));
    Map<String, Schema> schemas = new LinkedHashMap<>();
    schemas.put(
        "Plain", object(Map.of("name", singleType("string"), "memo", singleType("string"))));

    // when
    customizer.customise(openApi(schemas));

    // then
    assertThat(schemas.get("Plain").getRequired()).containsExactlyInAnyOrder("name", "memo");
  }

  @Test
  @DisplayName("한 스키마 이름이 서로 다른 타입을 가리키면 엉뚱한 record 로 표시하지 않고 실패한다")
  void customize_sameSchemaNameDifferentTypes_throwsIllegalState() throws Exception {
    // given
    customizer.customize(operationReturning(ref("Plain")), handler("plain"));

    // when & then
    assertThatThrownBy(
            () -> customizer.customize(operationReturning(ref("Plain")), handler("otherPlain")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plain");
  }

  @Test
  @DisplayName("같은 타입이 여러 operation 에서 나오는 것은 괜찮다")
  void customize_sameSchemaNameSameType_ok() throws Exception {
    // given
    customizer.customize(operationReturning(ref("Plain")), handler("plain"));

    // when
    customizer.customize(operationReturning(ref("Plain")), handler("plain"));

    // then: 예외 없음
  }

  @Test
  @DisplayName("응답 스키마를 요청 본문에도 쓰면 요청의 선택 입력이 필수로 보이므로 실패한다")
  void customise_schemaSharedWithRequestBody_throwsIllegalState() throws Exception {
    // given
    customizer.customize(operationReturning(ref("Plain")), handler("plain"));
    Map<String, Schema> schemas = new LinkedHashMap<>();
    schemas.put(
        "Plain", object(Map.of("name", singleType("string"), "memo", singleType("string"))));
    OpenAPI openApi = openApi(schemas);
    openApi.paths(
        new Paths()
            .addPathItem(
                "/plain",
                new PathItem()
                    .post(
                        new Operation()
                            .requestBody(
                                new RequestBody()
                                    .content(
                                        new Content()
                                            .addMediaType(
                                                "application/json",
                                                new MediaType().schema(ref("Plain"))))))));

    // when & then
    assertThatThrownBy(() -> customizer.customise(openApi))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plain");
  }

  @Test
  @DisplayName("요청 본문 record 의 필드로 응답 스키마가 들어 있어도 실패한다 (최상위 본문만 보지 않는다)")
  void customise_responseSchemaNestedInRequestBody_throwsIllegalState() throws Exception {
    // given
    customizer.customize(operationReturning(ref("Plain")), handler("plain"));
    Map<String, Schema> schemas = new LinkedHashMap<>();
    schemas.put(
        "Plain", object(Map.of("name", singleType("string"), "memo", singleType("string"))));
    schemas.put("Wrapper", object(Map.of("items", new ArraySchema().items(ref("Plain")))));
    OpenAPI openApi = openApi(schemas);
    openApi.paths(
        new Paths()
            .addPathItem(
                "/wrapper",
                new PathItem()
                    .post(
                        new Operation()
                            .requestBody(
                                new RequestBody()
                                    .content(
                                        new Content()
                                            .addMediaType(
                                                "application/json",
                                                new MediaType().schema(ref("Wrapper"))))))));

    // when & then
    assertThatThrownBy(() -> customizer.customise(openApi))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plain");
  }

  @Test
  @DisplayName("배열 응답인데 반환 타입이 Collection 이 아니면(X[]) 항목 타입을 몰라 실패한다")
  void customize_arrayBodyWithNonCollectionReturn_throwsIllegalState() throws Exception {
    // given
    Operation operation = operationReturning(new ArraySchema().items(ref("Plain")));
    HandlerMethod handler = handler("plainArray");

    // when & then
    assertThatThrownBy(() -> customizer.customize(operation, handler))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Plain");
  }
}
