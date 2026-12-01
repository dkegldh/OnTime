package com.ontime.global.auth.oauth;

import com.ontime.global.auth.service.AuthTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/** 소셜 로그인 성공: 1회용 로그인 코드를 만들어, 첫 로그인 여부와 함께 프론트 콜백으로 리다이렉트한다. */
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
    String loginCode = authTokenService.issueLoginCode(user.userId());
    response.sendRedirect(redirects.success(loginCode, user.newUser()));
  }
}
