package com.ontime.global.auth;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 보안 필터(액세스 토큰) → {@code @LoginUser} 주입까지 실제 필터 체인으로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({
  TestcontainersConfiguration.class,
  MutableClockConfig.class,
  LoginUserIntegrationTest.LoginUserTestController.class
})
class LoginUserIntegrationTest {

  private static final String LOGIN_USER_PATH = "/api/v1/test/login-user";

  /** {@code @LoginUser} 를 쓰지 않는 API. 그래도 /api/** 라 토큰이 있어야 한다. */
  private static final String NO_LOGIN_USER_PATH = "/api/v1/test/no-login-user";

  private static final String FRONTEND = "http://localhost:5173";

  /** 손으로 계산한 만료 시각: NOW(2026-11-25T03:00:00Z) + 30분. */
  private static final Instant EXPIRES = Instant.parse("2026-11-25T03:30:00Z");

  @RestController
  static class LoginUserTestController {
    @GetMapping(LOGIN_USER_PATH)
    Map<String, Long> me(@LoginUser Long userId) {
      return Map.of("userId", userId);
    }

    @GetMapping(NO_LOGIN_USER_PATH)
    Map<String, String> open() {
      return Map.of("status", "reached");
    }
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private UserRepository userRepository;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private MutableClock clock;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
  }

  @AfterEach
  void tearDown() {
    userRepository.deleteAllInBatch();
  }

  private String bearer(Long userId) {
    return "Bearer " + jwtProvider.issue(userId).token();
  }

  private ResultActions getWithAuthorization(String path, String authorization) throws Exception {
    return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, authorization));
  }

  private static void expectUnauthorizedJson(ResultActions result) throws Exception {
    result
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
        .andExpect(jsonPath("$.message").value("로그인이 필요해요."));
  }

  @Test
  @DisplayName("발급한 액세스 토큰으로 부르면 @LoginUser 에 토큰의 사용자 id가 들어온다")
  void loginUser_validToken_injectsUserId() throws Exception {
    // given
    Long userId = userRepository.save(User.create("지각대장")).getId();

    // when
    ResultActions result = getWithAuthorization(LOGIN_USER_PATH, bearer(userId));

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(userId));
  }

  @Test
  @DisplayName("토큰 없이 부르면 401 UNAUTHORIZED JSON 을 받는다")
  void loginUser_noToken_respondsUnauthorizedJson() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get(LOGIN_USER_PATH));

    // then
    expectUnauthorizedJson(result);
  }

  @Test
  @DisplayName("@LoginUser 를 쓰지 않는 API 도 토큰 없이 부르면 401 이다 (기본이 막힘)")
  void apiWithoutLoginUser_noToken_respondsUnauthorized() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get(NO_LOGIN_USER_PATH));

    // then
    expectUnauthorizedJson(result);
  }

  @Test
  @DisplayName("@LoginUser 를 쓰지 않는 API 도 토큰이 있으면 부를 수 있다")
  void apiWithoutLoginUser_validToken_reached() throws Exception {
    // when
    ResultActions result = getWithAuthorization(NO_LOGIN_USER_PATH, bearer(1L));

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("reached"));
  }

  @Test
  @DisplayName("예전 X-User-Id 헤더만 보내면 401 이다")
  void loginUser_legacyUserIdHeaderOnly_respondsUnauthorized() throws Exception {
    // given
    Long userId = userRepository.save(User.create("지각대장")).getId();

    // when
    ResultActions result =
        mockMvc.perform(get(LOGIN_USER_PATH).header("X-User-Id", userId.toString()));

    // then
    expectUnauthorizedJson(result);
  }

  @Test
  @DisplayName("위조 토큰이면 401 UNAUTHORIZED JSON 을 받는다")
  void loginUser_malformedToken_respondsUnauthorizedJson() throws Exception {
    // when
    ResultActions result = getWithAuthorization(LOGIN_USER_PATH, "Bearer not-a-jwt");

    // then
    expectUnauthorizedJson(result);
  }

  @Test
  @DisplayName("토큰은 맞지만 사용자가 없으면 401 UNAUTHORIZED 를 받는다")
  void loginUser_tokenOfMissingUser_respondsUnauthorized() throws Exception {
    // when
    ResultActions result = getWithAuthorization(LOGIN_USER_PATH, bearer(999_999L));

    // then
    expectUnauthorizedJson(result);
  }

  @Test
  @DisplayName("만료 1초 전에는 통과한다")
  void loginUser_oneSecondBeforeExpiry_ok() throws Exception {
    // given
    Long userId = userRepository.save(User.create("지각대장")).getId();
    String authorization = bearer(userId);
    clock.setInstant(EXPIRES.minusSeconds(1));

    // when
    ResultActions result = getWithAuthorization(LOGIN_USER_PATH, authorization);

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(userId));
  }

  @Test
  @DisplayName("만료 시각 정각부터는 401 UNAUTHORIZED 를 받는다")
  void loginUser_atExpiry_respondsUnauthorized() throws Exception {
    // given
    Long userId = userRepository.save(User.create("지각대장")).getId();
    String authorization = bearer(userId);
    clock.setInstant(EXPIRES);

    // when
    ResultActions result = getWithAuthorization(LOGIN_USER_PATH, authorization);

    // then
    expectUnauthorizedJson(result);
  }

  @Test
  @DisplayName("헬스 체크는 토큰 없이 부를 수 있다")
  void health_noToken_ok() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get("/api/v1/health"));

    // then
    result.andExpect(status().isOk());
  }

  @Test
  @DisplayName("열린 인증 API 는 만료·위조 토큰이 같이 와도 막히지 않는다 (로그아웃 204)")
  void authApi_withInvalidToken_notBlocked() throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(
            post("/api/v1/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"));

    // then
    result.andExpect(status().isNoContent());
  }

  @Test
  @DisplayName("보호된 API 의 CORS preflight 는 토큰 없이 통과하고 Authorization 헤더를 허용한다")
  void preflight_protectedApi_allowedWithoutToken() throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(
            options("/api/v1/meeting-groups")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND))
        .andExpect(
            header()
                .string(
                    HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                    containsString("authorization")));
  }

  @Test
  @DisplayName("제거한 개발용 사용자 API 는 토큰이 있어도 404 이다")
  void devUserApi_removed_notFound() throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(
            post("/api/v1/dev/users")
                .header(HttpHeaders.AUTHORIZATION, bearer(1L))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"지각대장\"}"));

    // then
    result.andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("Swagger UI 는 토큰 없이 열린다")
  void swaggerUi_noToken_ok() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get("/swagger-ui/index.html"));

    // then
    result.andExpect(status().isOk());
  }

  @Test
  @DisplayName("API 문서는 토큰 없이 볼 수 있고, 인증 방식은 HTTP Bearer(JWT) 다")
  void apiDocs_noToken_okWithBearerScheme() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get("/v3/api-docs"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.type").value("http"))
        .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
        .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.bearerFormat").value("JWT"));
  }
}
