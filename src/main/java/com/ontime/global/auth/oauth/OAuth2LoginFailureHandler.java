package com.ontime.global.auth.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;

/** 소셜 로그인 실패: 원인은 로그에 남기고, 프론트 콜백에는 {@code error=login_failed} 만 알린다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2LoginFailureHandler implements AuthenticationFailureHandler {

  private final OAuth2LoginRedirects redirects;

  @Override
  public void onAuthenticationFailure(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
      throws IOException {
    // 사용자가 동의를 취소하거나(access_denied) 콜백을 다시 열면(state 없음) 흔히 일어나는 실패라 INFO 로 남긴다.
    String errorCode =
        exception instanceof OAuth2AuthenticationException oauth2
            ? oauth2.getError().getErrorCode()
            : exception.getClass().getSimpleName();
    if (SocialOAuth2UserService.SERVER_ERROR.equals(errorCode)) {
      // 사용자 탓이 아닌 서버 쪽 실패(DB 오류 등)는 원인을 찾을 수 있게 스택과 함께 남긴다.
      log.warn("소셜 로그인 서버 처리 실패", exception);
    } else {
      log.info("소셜 로그인 실패: {}", errorCode);
    }
    response.sendRedirect(redirects.failure());
  }
}
