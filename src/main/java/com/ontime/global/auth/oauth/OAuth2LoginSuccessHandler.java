package com.ontime.global.auth.oauth;

import com.ontime.global.auth.service.AuthTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/** 소셜 로그인 성공: 1회용 로그인 코드를 만들어, 첫 로그인 여부와 함께 프론트 콜백으로 리다이렉트한다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {

  private final OAuth2LoginRedirects redirects;
  private final AuthTokenService authTokenService;

  @Override
  public void onAuthenticationSuccess(
      HttpServletRequest request, HttpServletResponse response, Authentication authentication)
      throws IOException {
    if (!(authentication.getPrincipal() instanceof SocialLoginUser user)) {
      // SocialOAuth2UserService 가 항상 SocialLoginUser 를 돌려주므로 여기 오면 설정이 잘못된 것이다.
      throw new IllegalStateException(
          "소셜 로그인 principal 이 SocialLoginUser 가 아닙니다: " + authentication.getPrincipal());
    }
    String loginCode;
    try {
      loginCode = authTokenService.issueLoginCode(user.userId());
    } catch (RuntimeException e) {
      // Redis 장애 등 서버 쪽 실패. 백엔드 오류 화면에 남기지 않고 프론트 실패 콜백으로 보낸다. (가입은 이미 끝났으므로
      // 다시 로그인하면 같은 사용자로 이어진다)
      log.warn("소셜 로그인 코드 발급 실패", e);
      response.sendRedirect(redirects.failure());
      return;
    }
    response.sendRedirect(redirects.success(loginCode, user.newUser()));
  }
}
