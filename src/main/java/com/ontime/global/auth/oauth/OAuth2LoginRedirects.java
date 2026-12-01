package com.ontime.global.auth.oauth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/** 소셜 로그인이 끝난 뒤 브라우저를 보낼 프론트엔드 주소. */
@Component
public class OAuth2LoginRedirects {

  public static final String CALLBACK_PATH = "/oauth/callback";

  /** 실패 리다이렉트의 {@code error} 값. 원인(제공자 오류, state 불일치 등)은 서버 로그에만 남기고 프론트에는 한 가지로 알린다. */
  public static final String LOGIN_FAILED = "login_failed";

  private final String frontendUrl;

  public OAuth2LoginRedirects(@Value("${app.frontend-url}") String frontendUrl) {
    this.frontendUrl = frontendUrl;
  }

  /**
   * {@code {frontend}/oauth/callback?code={로그인 코드}&newUser={true|false}}. 토큰은 URL 에 싣지 않고, 프론트가 1회용 코드를
   * {@code POST /api/v1/auth/token} 으로 교환한다. (코드는 base64url 이라 인코딩할 문자가 없다)
   */
  public String success(String loginCode, boolean newUser) {
    return callback().queryParam("code", loginCode).queryParam("newUser", newUser).toUriString();
  }

  /** {@code {frontend}/oauth/callback?error=login_failed} */
  public String failure() {
    return callback().queryParam("error", LOGIN_FAILED).toUriString();
  }

  private UriComponentsBuilder callback() {
    return UriComponentsBuilder.fromUriString(frontendUrl).path(CALLBACK_PATH);
  }
}
