package com.ontime.global.auth.token;

import com.ontime.global.auth.jwt.JwtProperties;
import java.time.Duration;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * 리프레시 토큰 쿠키.
 *
 * <ul>
 *   <li>{@code HttpOnly}: 프론트 JS 가 읽을 수 없다(XSS 로 리프레시 토큰을 빼 갈 수 없음).
 *   <li>{@code SameSite=Strict}: 다른 사이트에서 시작한 요청에는 실리지 않는다(재발급·로그아웃 CSRF 방지). 그래서 운영에서 프론트와
 *       API 는 같은 사이트(등록 도메인)여야 한다.
 *   <li>{@code Path=/api/v1/auth}: 인증 API 에만 실리고 다른 API 요청에는 실리지 않는다.
 *   <li>{@code Secure}: 설정값. https 가 아닌 로컬만 false.
 * </ul>
 */
@Component
public class RefreshTokenCookies {

  public static final String NAME = "refresh_token";
  public static final String PATH = "/api/v1/auth";

  private final Duration maxAge;
  private final boolean secure;

  public RefreshTokenCookies(JwtProperties properties) {
    this.maxAge = properties.refreshTokenValidity();
    this.secure = properties.refreshCookieSecure();
  }

  public ResponseCookie of(String refreshToken) {
    return base(refreshToken).maxAge(maxAge).build();
  }

  /** 브라우저에서 쿠키를 지우는 Set-Cookie ({@code Max-Age=0}). */
  public ResponseCookie expired() {
    return base("").maxAge(Duration.ZERO).build();
  }

  private ResponseCookie.ResponseCookieBuilder base(String value) {
    return ResponseCookie.from(NAME, value)
        .httpOnly(true)
        .secure(secure)
        .sameSite("Strict")
        .path(PATH);
  }
}
