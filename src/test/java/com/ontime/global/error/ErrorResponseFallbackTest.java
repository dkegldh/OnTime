package com.ontime.global.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.support.DatabaseCleaner;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.net.http.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code GlobalExceptionHandler} 의 전체 예외 처리. Spring 기본 에러 처리({@code /error} 재디스패치)를 거치는지가 핵심이라
 * MockMvc 가 아니라 실제 서버에 요청한다. 모든 요청은 토큰을 붙여 인증된 상태로 보낸다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, ErrorResponseFallbackTest.ThrowingController.class})
@ExtendWith(OutputCaptureExtension.class)
class ErrorResponseFallbackTest {

  private static final String INTERNAL_DETAIL = "내부 상세 secret-db-host:5432";

  @RestController
  static class ThrowingController {
    @GetMapping("/api/v1/test/unexpected")
    String unexpected() {
      throw new IllegalStateException(INTERNAL_DETAIL);
    }

    @GetMapping("/api/v1/test/access-denied")
    String accessDenied() {
      throw new AccessDeniedException("거부");
    }

    @GetMapping("/api/v1/test/authentication")
    String authentication() {
      throw new BadCredentialsException("인증 실패");
    }

    /** 경로에 없는 변수를 받는 매핑 실수. Spring 은 500 상태의 MissingPathVariableException 을 던진다. */
    @GetMapping("/api/v1/test/missing-path-variable")
    String missingPathVariable(@PathVariable("id") Long id) {
      return String.valueOf(id);
    }

    @GetMapping("/api/v1/test/unmapped-status")
    String unmappedStatus() {
      throw new ResponseStatusException(HttpStatus.I_AM_A_TEAPOT);
    }

    @GetMapping("/api/v1/test/required-param")
    String requiredParam(@RequestParam String name) {
      return name;
    }
  }

  @LocalServerPort private int port;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private UserRepository userRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private ObjectMapper objectMapper;

  private RestClient client;
  private String bearer;

  @BeforeEach
  void setUp() {
    HttpClient noRedirect =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    client =
        RestClient.builder()
            .requestFactory(new JdkClientHttpRequestFactory(noRedirect))
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    Long userId = userRepository.save(User.create("멤버")).getId();
    bearer = "Bearer " + jwtProvider.issue(userId).token();
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private ResponseEntity<String> request(HttpMethod method, String path) {
    return client
        .method(method)
        .uri(path)
        .header(HttpHeaders.AUTHORIZATION, bearer)
        .retrieve()
        .toEntity(String.class);
  }

  private JsonNode body(ResponseEntity<String> response) {
    return objectMapper.readTree(response.getBody());
  }

  @Test
  @DisplayName("토큰이 있는데 없는 API 경로를 부르면 404 NOT_FOUND 형식으로 응답하고 서버 오류 로그는 남기지 않는다")
  void unknownPath_withToken_notFoundErrorResponse(CapturedOutput output) {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/no-such-path");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(404);
    assertThat(body(response).path("code").asString()).isEqualTo("NOT_FOUND");
    assertThat(body(response).path("message").asString()).isEqualTo("요청한 주소를 찾을 수 없어요.");
    assertThat(output.getOut()).doesNotContain("처리하지 못한 예외");
  }

  @Test
  @DisplayName("POST 전용 API 를 GET 으로 부르면 405 METHOD_NOT_ALLOWED 형식이고 Allow 헤더는 그대로 남는다")
  void unsupportedMethod_methodNotAllowedErrorResponseWithAllowHeader() {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/meetings/1/arrive");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(405);
    assertThat(response.getHeaders().getAllow()).containsExactly(HttpMethod.POST);
    assertThat(body(response).path("code").asString()).isEqualTo("METHOD_NOT_ALLOWED");
    assertThat(body(response).path("message").asString()).isEqualTo("지원하지 않는 요청 방식이에요.");
  }

  @Test
  @DisplayName("JSON 을 받는 API 에 text/plain 으로 보내면 415 UNSUPPORTED_MEDIA_TYPE 형식이고 Accept 헤더에 JSON 이 있다")
  void unsupportedContentType_unsupportedMediaTypeErrorResponseWithAcceptHeader() {
    // when
    ResponseEntity<String> response =
        client
            .post()
            .uri("/api/v1/meetings/1/arrive")
            .header(HttpHeaders.AUTHORIZATION, bearer)
            .contentType(MediaType.TEXT_PLAIN)
            .body("위치")
            .retrieve()
            .toEntity(String.class);

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(415);
    assertThat(response.getHeaders().getAccept()).contains(MediaType.APPLICATION_JSON);
    assertThat(body(response).path("code").asString()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    assertThat(body(response).path("message").asString()).isEqualTo("지원하지 않는 요청 형식이에요.");
  }

  @Test
  @DisplayName("필수 요청 파라미터가 없으면 400 VALIDATION_FAILED 형식으로 응답한다")
  void missingRequiredParam_validationFailedErrorResponse() {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/test/required-param");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(body(response).path("code").asString()).isEqualTo("VALIDATION_FAILED");
    assertThat(body(response).path("message").asString()).isEqualTo("입력값을 확인해 주세요.");
  }

  @Test
  @DisplayName("처리하지 못한 예외는 500 INTERNAL_SERVER_ERROR 형식이고, 내부 메시지는 응답에 없이 로그에만 남는다")
  void unexpectedException_internalServerErrorWithoutInternalDetail(CapturedOutput output) {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/test/unexpected");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(500);
    assertThat(body(response).path("code").asString()).isEqualTo("INTERNAL_SERVER_ERROR");
    assertThat(body(response).path("message").asString())
        .isEqualTo("일시적인 오류가 생겼어요. 잠시 후 다시 시도해 주세요.");
    assertThat(response.getBody()).doesNotContain("secret-db-host");
    assertThat(output.getOut().lines())
        .anyMatch(line -> line.contains("ERROR") && line.contains("처리하지 못한 예외"));
    assertThat(output.getOut())
        .contains("IllegalStateException: " + INTERNAL_DETAIL)
        .contains("at com.ontime.global.error.ErrorResponseFallbackTest$ThrowingController.unexpected");
  }

  @Test
  @DisplayName("컨트롤러에서 난 AccessDeniedException 은 500 으로 바꾸지 않고 Spring Security 가 403 으로 처리하고 서버 오류 로그는 남기지 않는다")
  void accessDenied_handledBySecurityAsForbidden(CapturedOutput output) {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/test/access-denied");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(403);
    assertThat(response.getBody()).doesNotContain("INTERNAL_SERVER_ERROR");
    assertThat(output.getOut()).doesNotContain("처리하지 못한 예외");
  }

  @Test
  @DisplayName("컨트롤러에서 난 AuthenticationException 은 500 으로 바꾸지 않고 Spring Security 가 401 UNAUTHORIZED 로 처리한다")
  void authenticationException_handledBySecurityAsUnauthorized() {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/test/authentication");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(401);
    assertThat(body(response).path("code").asString()).isEqualTo("UNAUTHORIZED");
  }

  @Test
  @DisplayName("5xx 상태의 Spring 예외(매핑 실수의 MissingPathVariableException)는 500 INTERNAL_SERVER_ERROR 형식이고 로그를 남긴다")
  void frameworkServerError_internalServerErrorAndLogged(CapturedOutput output) {
    // when
    ResponseEntity<String> response =
        request(HttpMethod.GET, "/api/v1/test/missing-path-variable");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(500);
    assertThat(body(response).path("code").asString()).isEqualTo("INTERNAL_SERVER_ERROR");
    assertThat(output.getOut())
        .contains("처리하지 못한 예외")
        .contains("MissingPathVariableException");
  }

  @Test
  @DisplayName("ErrorCode 로 바꾸지 않는 상태(418)의 Spring 예외는 500 으로 바꾸지 않고 그 상태 그대로 Spring 기본 처리에 맡기고 서버 오류 로그는 남기지 않는다")
  void unmappedFrameworkStatus_keepsOriginalStatus(CapturedOutput output) {
    // when
    ResponseEntity<String> response = request(HttpMethod.GET, "/api/v1/test/unmapped-status");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(418);
    assertThat(response.getBody()).doesNotContain("INTERNAL_SERVER_ERROR");
    assertThat(output.getOut()).doesNotContain("처리하지 못한 예외");
  }

  @Test
  @DisplayName("Accept 에 JSON 이 없으면 이 형식으로 쓸 수 없어 Spring 기본 처리대로 본문 없는 406 이다")
  void notAcceptable_keepsSpringDefaultWithoutBody() {
    // when
    ResponseEntity<String> response =
        client
            .get()
            .uri("/api/v1/meeting-groups")
            .header(HttpHeaders.AUTHORIZATION, bearer)
            .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_XML_VALUE)
            .retrieve()
            .toEntity(String.class);

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(406);
    assertThat(response.getBody()).isNull();
  }
}
