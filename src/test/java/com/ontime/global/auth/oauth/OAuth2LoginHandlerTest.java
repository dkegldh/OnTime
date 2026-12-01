package com.ontime.global.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.ontime.global.auth.service.AuthTokenService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

class OAuth2LoginHandlerTest {

  private static final String FRONTEND_URL = "https://app.ontime.test";

  private final OAuth2LoginRedirects redirects = new OAuth2LoginRedirects(FRONTEND_URL);
  private final AuthTokenService authTokenService = mock(AuthTokenService.class);
  private final OAuth2LoginSuccessHandler successHandler =
      new OAuth2LoginSuccessHandler(redirects, authTokenService);
  private final OAuth2LoginFailureHandler failureHandler = new OAuth2LoginFailureHandler(redirects);

  private static OAuth2AuthenticationToken authenticationOf(SocialLoginUser user) {
    return new OAuth2AuthenticationToken(user, List.of(), "kakao");
  }

  @Test
  @DisplayName("첫 로그인 성공이면 그 사용자의 로그인 코드와 newUser=true 를 붙여 프론트 콜백으로 리다이렉트한다")
  void onSuccess_newUser_redirectsWithLoginCodeAndNewUserTrue() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();
    given(authTokenService.issueLoginCode(1L)).willReturn("code-for-user-1");

    // when
    successHandler.onAuthenticationSuccess(
        new MockHttpServletRequest(), response, authenticationOf(new SocialLoginUser(1L, true)));

    // then
    assertThat(response.getRedirectedUrl())
        .isEqualTo("https://app.ontime.test/oauth/callback?code=code-for-user-1&newUser=true");
  }

  @Test
  @DisplayName("이미 가입한 사용자의 로그인 성공이면 그 사용자의 로그인 코드와 newUser=false 로 리다이렉트한다")
  void onSuccess_existingUser_redirectsWithLoginCodeAndNewUserFalse() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();
    given(authTokenService.issueLoginCode(7L)).willReturn("code-for-user-7");

    // when
    successHandler.onAuthenticationSuccess(
        new MockHttpServletRequest(), response, authenticationOf(new SocialLoginUser(7L, false)));

    // then
    assertThat(response.getRedirectedUrl())
        .isEqualTo("https://app.ontime.test/oauth/callback?code=code-for-user-7&newUser=false");
  }

  @Test
  @DisplayName("로그인 코드 발급이 실패하면(Redis 장애 등) 500 대신 프론트 실패 콜백(error=login_failed)으로 보낸다")
  void onSuccess_loginCodeIssueFails_redirectsToFailure() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();
    given(authTokenService.issueLoginCode(1L))
        .willThrow(new IllegalStateException("Redis connection refused"));

    // when
    successHandler.onAuthenticationSuccess(
        new MockHttpServletRequest(), response, authenticationOf(new SocialLoginUser(1L, true)));

    // then
    assertThat(response.getRedirectedUrl())
        .isEqualTo("https://app.ontime.test/oauth/callback?error=login_failed");
  }

  @Test
  @DisplayName("principal 이 SocialLoginUser 가 아니면 리다이렉트하지 않고 설정 오류로 실패한다")
  void onSuccess_unexpectedPrincipal_failsWithoutRedirect() {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();
    OAuth2AuthenticationToken authentication =
        new OAuth2AuthenticationToken(
            new DefaultOAuth2User(List.of(), Map.of("id", "1"), "id"), List.of(), "kakao");

    // when, then
    assertThatThrownBy(
            () ->
                successHandler.onAuthenticationSuccess(
                    new MockHttpServletRequest(), response, authentication))
        .isInstanceOf(IllegalStateException.class);
    assertThat(response.getRedirectedUrl()).isNull();
  }

  @Test
  @DisplayName("OAuth2 실패면 원인과 관계없이 error=login_failed 로 리다이렉트한다")
  void onFailure_oauth2Error_redirectsWithLoginFailed() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    failureHandler.onAuthenticationFailure(
        new MockHttpServletRequest(),
        response,
        new OAuth2AuthenticationException(new OAuth2Error("access_denied")));

    // then
    assertThat(response.getRedirectedUrl())
        .isEqualTo("https://app.ontime.test/oauth/callback?error=login_failed");
  }

  @Test
  @DisplayName("가입 중 서버 오류(server_error)도 WARN 로그만 남기고 error=login_failed 로 리다이렉트한다")
  void onFailure_serverError_redirectsWithLoginFailed() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();
    OAuth2AuthenticationException serverError =
        new OAuth2AuthenticationException(
            new OAuth2Error(SocialOAuth2UserService.SERVER_ERROR),
            new IllegalStateException("DB down"));

    // when
    failureHandler.onAuthenticationFailure(new MockHttpServletRequest(), response, serverError);

    // then
    assertThat(response.getRedirectedUrl())
        .isEqualTo("https://app.ontime.test/oauth/callback?error=login_failed");
  }

  @Test
  @DisplayName("OAuth2 가 아닌 인증 실패도 error=login_failed 로 리다이렉트한다")
  void onFailure_otherAuthenticationError_redirectsWithLoginFailed() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    failureHandler.onAuthenticationFailure(
        new MockHttpServletRequest(), response, new BadCredentialsException("bad"));

    // then
    assertThat(response.getRedirectedUrl())
        .isEqualTo("https://app.ontime.test/oauth/callback?error=login_failed");
  }
}
