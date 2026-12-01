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

  /** {@code {frontend}/oauth/callback?newUser={true|false}}. 토큰 전달은 JWT 이슈에서 붙인다. */
  public String success(boolean newUser) {
    return callback().queryParam("newUser", newUser).toUriString();
  }

  /** {@code {frontend}/oauth/callback?error=login_failed} */
  public String failure() {
    return callback().queryParam("error", LOGIN_FAILED).toUriString();
  }

  private UriComponentsBuilder callback() {
    return UriComponentsBuilder.fromUriString(frontendUrl).path(CALLBACK_PATH);
  }
}
