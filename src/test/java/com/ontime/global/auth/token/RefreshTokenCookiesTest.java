package com.ontime.global.auth.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.global.auth.jwt.JwtProperties;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;

class RefreshTokenCookiesTest {

  private static RefreshTokenCookies cookies(boolean secure) {
    return new RefreshTokenCookies(
        new JwtProperties("x".repeat(32), Duration.ofMinutes(30), Duration.ofDays(14), secure));
  }

  @Test
  @DisplayName("리프레시 쿠키는 HttpOnly, SameSite=Strict, Path=/api/v1/auth, Max-Age=14일(1209600초)이다")
  void of_hasSecurityAttributesAndMaxAge() {
    // when
    ResponseCookie cookie = cookies(true).of("token-value");

    // then
    assertThat(cookie.getName()).isEqualTo("refresh_token");
    assertThat(cookie.getValue()).isEqualTo("token-value");
    assertThat(cookie.isHttpOnly()).isTrue();
    assertThat(cookie.getSameSite()).isEqualTo("Strict");
    assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
    assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofSeconds(1209600));
  }

  @Test
  @DisplayName("Secure 설정이 true 면 Secure 쿠키다 (운영 기본값)")
  void of_secureConfigured_secureCookie() {
    assertThat(cookies(true).of("v").isSecure()).isTrue();
  }

  @Test
  @DisplayName("Secure 설정이 false 면 Secure 가 아니다 (로컬 http)")
  void of_insecureConfigured_notSecure() {
    assertThat(cookies(false).of("v").isSecure()).isFalse();
  }

  @Test
  @DisplayName("지우는 쿠키는 Max-Age=0 이고, 브라우저가 같은 쿠키로 알아보도록 이름·Path 가 같다")
  void expired_maxAgeZeroWithSamePath() {
    // when
    ResponseCookie cookie = cookies(true).expired();

    // then
    assertThat(cookie.getName()).isEqualTo("refresh_token");
    assertThat(cookie.getMaxAge()).isEqualTo(Duration.ZERO);
    assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
    assertThat(cookie.getValue()).isEmpty();
    assertThat(cookie.isHttpOnly()).isTrue();
  }
}
