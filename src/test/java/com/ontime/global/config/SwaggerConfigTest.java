package com.ontime.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;

/** springdoc 이 만들어 주지 않는 입력(이미 있는 default 응답, 빈 명세)에서 에러 응답 customizer 의 분기를 확인한다. */
class SwaggerConfigTest {

  private final OpenApiCustomizer customizer = new SwaggerConfig().errorResponseCustomizer();

  @Test
  @DisplayName("이미 default 응답이 있는 operation 은 덮어쓰지 않는다")
  void errorResponseCustomizer_operationWithExistingDefault_keepsIt() {
    // given
    ApiResponse existing = new ApiResponse().description("직접 문서화한 에러");
    Operation operation =
        new Operation().responses(new ApiResponses()._default(existing));
    OpenAPI openApi =
        new OpenAPI().paths(new Paths().addPathItem("/api/v1/x", new PathItem().get(operation)));

    // when
    customizer.customise(openApi);

    // then
    assertThat(operation.getResponses().getDefault()).isSameAs(existing);
    assertThat(operation.getResponses().getDefault().getDescription()).isEqualTo("직접 문서화한 에러");
  }

  @Test
  @DisplayName("responses 가 없는 operation 에도 ErrorResponse 를 참조하는 default 응답을 붙인다")
  void errorResponseCustomizer_operationWithoutResponses_addsDefault() {
    // given
    Operation operation = new Operation();
    OpenAPI openApi =
        new OpenAPI().paths(new Paths().addPathItem("/api/v1/x", new PathItem().post(operation)));

    // when
    customizer.customise(openApi);

    // then
    assertThat(
            operation
                .getResponses()
                .getDefault()
                .getContent()
                .get("application/json")
                .getSchema()
                .get$ref())
        .isEqualTo("#/components/schemas/ErrorResponse");
  }

  @Test
  @DisplayName("components 와 paths 가 없는 빈 명세에도 두 스키마를 등록한다")
  void errorResponseCustomizer_emptyOpenApi_registersSchemas() {
    // given
    OpenAPI openApi = new OpenAPI();

    // when
    customizer.customise(openApi);

    // then
    assertThat(openApi.getComponents().getSchemas()).containsOnlyKeys("ErrorCode", "ErrorResponse");
    assertThat(openApi.getPaths()).isNull();
  }
}
