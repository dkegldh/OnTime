package com.ontime.global.config;

import com.ontime.global.auth.LoginUser;
import com.ontime.global.error.ErrorCode;
import com.ontime.global.error.ErrorResponse;
import com.ontime.global.idempotency.Idempotent;
import com.ontime.global.idempotency.IdempotencyInterceptor;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SwaggerConfig {

  private static final String BEARER_SCHEME = "bearerAuth";

  static final String ERROR_RESPONSE_SCHEMA = "ErrorResponse";
  static final String ERROR_CODE_SCHEMA = "ErrorCode";
  private static final String SCHEMA_REF_PREFIX = "#/components/schemas/";

  static {
    // @LoginUser 파라미터는 요청 값이 아니므로 문서에서 숨긴다.
    SpringDocUtils.getConfig().addAnnotationsToIgnore(LoginUser.class);
  }

  @Bean
  public OpenAPI openApi() {
    // Authorize 버튼에 액세스 토큰(앞의 "Bearer " 없이)을 넣는다.
    SecurityScheme bearer =
        new SecurityScheme()
            .type(SecurityScheme.Type.HTTP)
            .scheme("bearer")
            .bearerFormat("JWT")
            .description("POST /api/v1/auth/token 또는 /api/v1/auth/reissue 로 받은 액세스 토큰");
    return new OpenAPI()
        .info(new Info().title("OnTime API").version("v1"))
        .components(new Components().addSecuritySchemes(BEARER_SCHEME, bearer))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
  }

  /** {@link Idempotent} API 에 선택 헤더 {@code Idempotency-Key} 를 문서화한다. */
  @Bean
  public OperationCustomizer idempotencyKeyHeaderCustomizer() {
    return (operation, handlerMethod) -> {
      if (handlerMethod.hasMethodAnnotation(Idempotent.class)) {
        operation.addParametersItem(
            new HeaderParameter()
                .name(IdempotencyInterceptor.HEADER)
                .required(false)
                .description(
                    "중복 실행 방지 키(UUID 권장). 같은 키로 다시 보내면 다시 실행하지 않고 처음 성공한 응답을 돌려주며,"
                        + " 응답에 Idempotent-Replayed: true 가 붙어요. 성공한 응답은 24시간 보관해요.")
                .schema(new StringSchema().pattern("^[A-Za-z0-9_-]{1,64}$")));
      }
      return operation;
    };
  }

  /**
   * 모든 에러 응답의 형식({@link ErrorResponse})을 명세에 넣는다.
   *
   * <p>{@code GlobalExceptionHandler} 와 {@code ApiAuthenticationEntryPoint} 는 {@code ErrorResponse} 를
   * 직접 써서 springdoc 이 이 형식을 찾지 못한다. 그래서 스키마를 등록하고, 모든 operation 에 {@code default} 응답으로
   * 붙여 프론트엔드가 생성한 타입에서 에러 응답과 {@code code} 값 목록을 쓸 수 있게 한다.
   *
   * <p>엔드포인트별로 나올 수 있는 에러 코드는 문서화하지 않는다. {@code default} 하나가 성공 응답이 아닌 모든 상태 코드를 뜻한다.
   * 단, 클라이언트가 JSON 을 받지 않는 406 은 이 형식으로 쓸 수 없어 Spring 기본 처리로 끝난다. 응답 설명에 이 예외를 적는다.
   */
  @Bean
  public OpenApiCustomizer errorResponseCustomizer() {
    return openApi -> {
      Components components = openApi.getComponents();
      if (components == null) {
        components = new Components();
        openApi.setComponents(components);
      }
      components.addSchemas(ERROR_CODE_SCHEMA, errorCodeSchema());
      components.addSchemas(ERROR_RESPONSE_SCHEMA, errorResponseSchema());

      if (openApi.getPaths() == null) {
        return;
      }
      openApi.getPaths().values().stream()
          .map(PathItem::readOperations)
          .flatMap(List::stream)
          .forEach(SwaggerConfig::addDefaultErrorResponse);
    };
  }

  private static Schema<String> errorCodeSchema() {
    StringSchema schema = new StringSchema();
    Arrays.stream(ErrorCode.values()).map(ErrorCode::name).forEach(schema::addEnumItem);
    String codes =
        Arrays.stream(ErrorCode.values())
            .map(c -> "- `" + c.name() + "` (" + c.getStatus().value() + "): " + c.getMessage())
            .collect(Collectors.joining("\n"));
    return schema.description(
        "에러 코드. 화면 분기는 이 값으로 합니다. 괄호 안은 HTTP 상태 코드, 뒤는 기본 메시지입니다"
            + " (같은 코드라도 응답 message 가 더 구체적일 수 있어요).\n\n"
            + codes);
  }

  private static Schema<Object> errorResponseSchema() {
    return new ObjectSchema()
        .description("모든 에러 응답의 형식")
        .addProperty("code", new Schema<>().$ref(SCHEMA_REF_PREFIX + ERROR_CODE_SCHEMA))
        .addProperty(
            "message", new StringSchema().description("사용자에게 그대로 보여줄 한국어 안내 문구"))
        .required(List.of("code", "message"));
  }

  private static void addDefaultErrorResponse(Operation operation) {
    ApiResponses responses = operation.getResponses();
    if (responses == null) {
      responses = new ApiResponses();
      operation.setResponses(responses);
    }
    if (responses.getDefault() != null) {
      return;
    }
    responses.setDefault(
        new ApiResponse()
            .description(
                "에러. 인증 실패(401 UNAUTHORIZED), 없는 경로(404 NOT_FOUND), 지원하지 않는 메서드(405)·"
                    + "Content-Type(415), 서버 오류(500 INTERNAL_SERVER_ERROR)도 이 형식이에요."
                    + " 예외: Accept 에 JSON 이 없는 요청의 406 은 본문이 없어요.")
            .content(
                new Content()
                    .addMediaType(
                        org.springframework.http.MediaType.APPLICATION_JSON_VALUE,
                        new MediaType()
                            .schema(new Schema<>().$ref(SCHEMA_REF_PREFIX + ERROR_RESPONSE_SCHEMA)))));
  }
}
