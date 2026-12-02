package com.ontime.global.auth.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;

class JwtAuthenticationFilterTest {

  /** 정확히 32바이트(256비트). */
  private static final String SECRET = "0123456789abcdef0123456789abcdef";

  private static final String OTHER_SECRET = "fedcba9876543210fedcba9876543210";

  private static final Instant ISSUED = Instant.parse("2026-11-25T03:00:00Z");

  /** 손으로 계산한 만료 시각: 발급 + 30분. */
  private static final Instant EXPIRES = Instant.parse("2026-11-25T03:30:00Z");

  private static final Long USER_ID = 42L;

  private static JwtProvider providerAt(Instant now, String secret) {
    return new JwtProvider(
        new JwtProperties(secret, Duration.ofMinutes(30), Duration.ofDays(14), true),
        Clock.fixed(now, ZoneOffset.UTC));
  }

  private static String issuedToken() {
    return providerAt(ISSUED, SECRET).issue(USER_ID).token();
  }

  private MockFilterChain chain;

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  /** 서버 시각 {@code now} 의 필터로 Authorization 헤더 값(null이면 헤더 없음)을 거르고, 그 요청을 돌려준다. */
  private MockHttpServletRequest filter(Instant now, String authorization) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/meeting-groups");
    if (authorization != null) {
      request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
    }
    chain = new MockFilterChain();
    new JwtAuthenticationFilter(providerAt(now, SECRET))
        .doFilter(request, new MockHttpServletResponse(), chain);
    return request;
  }

  private static Authentication currentAuthentication() {
    return SecurityContextHolder.getContext().getAuthentication();
  }

  @Test
  @DisplayName("유효한 Bearer 토큰이면 토큰의 사용자 id를 principal 로 인증하고 다음 필터로 넘긴다")
  void doFilter_validToken_authenticatesUserId() throws Exception {
    // when
    filter(ISSUED, "Bearer " + issuedToken());

    // then
    assertThat(currentAuthentication()).isNotNull();
    assertThat(currentAuthentication().isAuthenticated()).isTrue();
    assertThat(currentAuthentication().getPrincipal()).isEqualTo(USER_ID);
    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  @DisplayName("인증을 요청 속성에도 저장해 /error 재디스패치에서도 이어진다")
  void doFilter_validToken_savesContextToRequestAttribute() throws Exception {
    // when
    MockHttpServletRequest request = filter(ISSUED, "Bearer " + issuedToken());

    // then
    Authentication saved =
        new RequestAttributeSecurityContextRepository()
            .loadDeferredContext(request)
            .get()
            .getAuthentication();
    assertThat(saved).isNotNull();
    assertThat(saved.getPrincipal()).isEqualTo(USER_ID);
  }

  @Test
  @DisplayName("인증 방식 이름은 대소문자를 가리지 않는다 (bearer)")
  void doFilter_lowercaseScheme_authenticates() throws Exception {
    // when
    filter(ISSUED, "bearer " + issuedToken());

    // then
    assertThat(currentAuthentication().getPrincipal()).isEqualTo(USER_ID);
  }

  @Test
  @DisplayName("토큰 앞뒤 공백은 무시하고 인증한다")
  void doFilter_tokenWithSurroundingSpaces_authenticates() throws Exception {
    // when
    filter(ISSUED, "Bearer  " + issuedToken() + " ");

    // then
    assertThat(currentAuthentication().getPrincipal()).isEqualTo(USER_ID);
  }

  @Test
  @DisplayName("만료 1초 전에는 인증한다")
  void doFilter_oneSecondBeforeExpiry_authenticates() throws Exception {
    // when
    filter(EXPIRES.minusSeconds(1), "Bearer " + issuedToken());

    // then
    assertThat(currentAuthentication().getPrincipal()).isEqualTo(USER_ID);
  }

  @Test
  @DisplayName("만료 시각 정각부터는 인증하지 않고 다음 필터로 넘긴다")
  void doFilter_atExpiry_notAuthenticated() throws Exception {
    // when
    filter(EXPIRES, "Bearer " + issuedToken());

    // then
    assertThat(currentAuthentication()).isNull();
    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  @DisplayName("Authorization 헤더가 없으면 인증하지 않고 다음 필터로 넘긴다")
  void doFilter_noHeader_notAuthenticated() throws Exception {
    // when
    filter(ISSUED, null);

    // then
    assertThat(currentAuthentication()).isNull();
    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  @DisplayName("Bearer 가 아닌 인증 방식이면 토큰이 맞아도 인증하지 않는다")
  void doFilter_otherScheme_notAuthenticated() throws Exception {
    // when
    filter(ISSUED, "Basic " + issuedToken());

    // then
    assertThat(currentAuthentication()).isNull();
    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  @DisplayName("접두어 뒤에 공백이 없으면(Bearer붙여쓰기) 인증하지 않는다")
  void doFilter_prefixWithoutSpace_notAuthenticated() throws Exception {
    // when
    filter(ISSUED, "Bearer" + issuedToken());

    // then
    assertThat(currentAuthentication()).isNull();
  }

  @Test
  @DisplayName("Bearer 뒤 토큰이 비었으면 인증하지 않는다")
  void doFilter_blankToken_notAuthenticated() throws Exception {
    // when
    filter(ISSUED, "Bearer   ");

    // then
    assertThat(currentAuthentication()).isNull();
    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  @DisplayName("다른 키로 서명한(위조) 토큰이면 인증하지 않는다")
  void doFilter_forgedToken_notAuthenticated() throws Exception {
    // given
    String forged = providerAt(ISSUED, OTHER_SECRET).issue(USER_ID).token();

    // when
    filter(ISSUED, "Bearer " + forged);

    // then
    assertThat(currentAuthentication()).isNull();
    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  @DisplayName("JWT 형식이 아닌 토큰이면 인증하지 않는다")
  void doFilter_malformedToken_notAuthenticated() throws Exception {
    // when
    filter(ISSUED, "Bearer not-a-jwt");

    // then
    assertThat(currentAuthentication()).isNull();
    assertThat(chain.getRequest()).isNotNull();
  }
}
