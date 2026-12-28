package com.ontime.global.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.global.auth.service.AuthTokenService;
import com.ontime.global.auth.token.RefreshTokenCookies;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

/** 인증 API 통합 테스트. 실제 Redis, 서버 시각은 2026-11-25T03:00:00Z 로 고정. 로컬 설정이라 쿠키 Secure 는 꺼져 있다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class AuthControllerTest {

  private static final String FRONTEND = "http://localhost:5173";

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthTokenService authTokenService;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private StringRedisTemplate redis;
  @Autowired private MutableClock clock;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    redis.getConnectionFactory().getConnection().serverCommands().flushAll();
  }

  private MockHttpServletResponse exchange(String code) throws Exception {
    return mockMvc
        .perform(
            post("/api/v1/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"))
        .andReturn()
        .getResponse();
  }

  /** Set-Cookie 에서 리프레시 토큰 값을 꺼낸다. */
  private static String refreshTokenOf(MockHttpServletResponse response) {
    return response.getCookie(RefreshTokenCookies.NAME).getValue();
  }

  private String loginAndGetRefreshToken(Long userId) throws Exception {
    return refreshTokenOf(exchange(authTokenService.issueLoginCode(userId)));
  }

  private static Cookie refreshCookie(String value) {
    return new Cookie(RefreshTokenCookies.NAME, value);
  }

  @Test
  @DisplayName("로그인 코드를 교환하면 액세스 토큰과 서버 시각+30분 만료 시각을 본문으로, 리프레시 토큰을 보안 속성 쿠키로 받는다")
  void token_validCode_returnsAccessTokenAndRefreshCookie() throws Exception {
    // given
    String code = authTokenService.issueLoginCode(42L);

    // when
    MockHttpServletResponse response = exchange(code);

    // then
    assertThat(response.getStatus()).isEqualTo(200);
    String accessToken = JsonPath.read(response.getContentAsString(), "$.accessToken");
    assertThat(jwtProvider.verify(accessToken)).isEqualTo(42L);
    assertThat((String) JsonPath.read(response.getContentAsString(), "$.accessTokenExpiresAt"))
        .isEqualTo("2026-11-25T03:30:00Z");
    assertThat(response.getContentAsString()).doesNotContain("refresh");
    String setCookie = response.getHeader(HttpHeaders.SET_COOKIE);
    assertThat(setCookie)
        .startsWith("refresh_token=")
        .contains("Path=/api/v1/auth", "Max-Age=1209600", "HttpOnly", "SameSite=Strict")
        .doesNotContain("Secure");
  }

  @Test
  @DisplayName("이미 쓴 로그인 코드는 401 INVALID_LOGIN_CODE 이고 리프레시 쿠키를 주지 않는다")
  void token_usedCode_unauthorizedWithoutCookie() throws Exception {
    // given
    String code = authTokenService.issueLoginCode(42L);
    exchange(code);

    // when, then
    mockMvc
        .perform(
            post("/api/v1/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_LOGIN_CODE"))
        .andExpect(jsonPath("$.message").value("로그인 정보가 만료됐어요. 다시 로그인해 주세요."))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
  }

  @Test
  @DisplayName("로그인 코드가 비어 있으면 400 VALIDATION_FAILED")
  void token_blankCode_validationFailed() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\" \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  @DisplayName("로그인 코드가 101자면 서비스까지 가지 않고 400 VALIDATION_FAILED")
  void token_codeOf101Chars_validationFailed() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + "a".repeat(101) + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  @DisplayName("로그인 코드가 100자면 길이 검증을 통과하고, 없는 코드라 401 INVALID_LOGIN_CODE")
  void token_codeOf100Chars_passesValidation() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + "a".repeat(100) + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_LOGIN_CODE"));
  }

  @Test
  @DisplayName("리프레시 쿠키로 재발급하면 새 액세스 토큰과 다른 값의 새 리프레시 쿠키를 받는다")
  void reissue_validCookie_rotatesCookie() throws Exception {
    // given
    String oldRefresh = loginAndGetRefreshToken(42L);

    // when
    MockHttpServletResponse response =
        mockMvc
            .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();

    // then
    String accessToken = JsonPath.read(response.getContentAsString(), "$.accessToken");
    assertThat(jwtProvider.verify(accessToken)).isEqualTo(42L);
    String newRefresh = refreshTokenOf(response);
    assertThat(newRefresh).isNotEqualTo(oldRefresh).isNotEmpty();
    assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=1209600");
  }

  @Test
  @DisplayName("방금 쓴 리프레시 쿠키로 유예시간 안에 다시 재발급하면(응답을 못 받은 재시도) 200 과 또 다른 새 쿠키를 받는다")
  void reissue_usedCookieWithinGrace_issuesNewCookie() throws Exception {
    // given
    String oldRefresh = loginAndGetRefreshToken(42L);
    String firstNew =
        refreshTokenOf(
            mockMvc
                .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse());
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(19));

    // when
    MockHttpServletResponse response =
        mockMvc
            .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();

    // then
    String accessToken = JsonPath.read(response.getContentAsString(), "$.accessToken");
    assertThat(jwtProvider.verify(accessToken)).isEqualTo(42L);
    assertThat(refreshTokenOf(response)).isNotEmpty().isNotIn(oldRefresh, firstNew);
    assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=1209600");
  }

  @Test
  @DisplayName("유예시간이 지난 옛 리프레시 쿠키로 재발급하면 401 INVALID_REFRESH_TOKEN 이고, 쿠키 삭제를 보내지 않는다")
  void reissue_usedCookieAfterGrace_unauthorizedWithoutClearingCookie() throws Exception {
    // given
    String oldRefresh = loginAndGetRefreshToken(42L);
    mockMvc
        .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
        .andExpect(status().isOk());
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(20));

    // when, then: 늦게 도착한 401 이 다른 탭이 받은 새 쿠키를 지우지 않도록 Set-Cookie 가 없어야 한다
    mockMvc
        .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"))
        .andExpect(jsonPath("$.message").value("로그인이 만료됐어요. 다시 로그인해 주세요."))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
  }

  @Test
  @DisplayName("리프레시 쿠키 없이 재발급하면 401 INVALID_REFRESH_TOKEN 이고 쿠키 삭제를 보내지 않는다")
  void reissue_withoutCookie_unauthorizedWithoutClearingCookie() throws Exception {
    mockMvc
        .perform(post("/api/v1/auth/reissue"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"))
        .andExpect(jsonPath("$.message").value("로그인이 만료됐어요. 다시 로그인해 주세요."))
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
  }

  @Test
  @DisplayName("재발급으로 받은 새 쿠키로 로그아웃하면, 유예시간 안이어도 옛 쿠키로 재발급할 수 없다")
  void logout_withinGrace_oldCookieRejected() throws Exception {
    // given
    String oldRefresh = loginAndGetRefreshToken(42L);
    String newRefresh =
        refreshTokenOf(
            mockMvc
                .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
                .andReturn()
                .getResponse());

    // when
    mockMvc
        .perform(post("/api/v1/auth/logout").cookie(refreshCookie(newRefresh)))
        .andExpect(status().isNoContent());

    // then
    mockMvc
        .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(oldRefresh)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
  }

  @Test
  @DisplayName("로그아웃하면 204 와 쿠키 삭제를 받고, 그 리프레시 토큰으로는 재발급할 수 없다")
  void logout_withCookie_revokesAndClearsCookie() throws Exception {
    // given
    String refresh = loginAndGetRefreshToken(42L);

    // when, then
    mockMvc
        .perform(post("/api/v1/auth/logout").cookie(refreshCookie(refresh)))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
    mockMvc
        .perform(post("/api/v1/auth/reissue").cookie(refreshCookie(refresh)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("쿠키 없이 로그아웃해도 204 (멱등)")
  void logout_withoutCookie_noContent() throws Exception {
    mockMvc
        .perform(post("/api/v1/auth/logout"))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
  }

  @Test
  @DisplayName("프론트 주소에서 온 재발급 preflight 는 그 출처와 credentials 를 허용한다")
  void preflight_fromFrontend_allowedWithCredentials() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/auth/reissue")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
  }

  @Test
  @DisplayName("JSON 본문을 보내는 토큰 교환 preflight(Content-Type 헤더 요청)를 허용한다")
  void preflight_tokenWithContentTypeHeader_allowed() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/auth/token")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND))
        .andExpect(
            header()
                .string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("content-type")));
  }

  @Test
  @DisplayName("다른 출처의 preflight 는 403 이고 허용 헤더를 주지 않는다")
  void preflight_fromOtherOrigin_rejected() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/auth/reissue")
                .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
  }

  @Test
  @DisplayName("프론트 출처의 실제 요청 응답은 Location, Idempotent-Replayed 헤더를 프론트가 읽을 수 있게 노출한다")
  void corsResponse_fromFrontend_exposesLocationAndIdempotentReplayed() throws Exception {
    // when: 노출 헤더는 한 헤더 안에 쉼표로 이어 온다 ("Location, Idempotent-Replayed")
    List<String> exposed =
        mockMvc
            .perform(get("/api/v1/health").header(HttpHeaders.ORIGIN, FRONTEND))
            .andReturn()
            .getResponse()
            .getHeaders(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS)
            .stream()
            .flatMap(value -> Arrays.stream(value.split(",")))
            .map(String::trim)
            .toList();

    // then
    assertThat(exposed).contains(HttpHeaders.LOCATION, "Idempotent-Replayed");
  }
}
