package com.ontime.global.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.ontime.user.domain.SocialProvider;
import com.ontime.user.dto.SocialLoginResult;
import com.ontime.user.dto.SocialProfile;
import com.ontime.user.service.SocialLoginService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;

@ExtendWith(MockitoExtension.class)
class SocialOAuth2UserServiceTest {

  private static final Instant ISSUED_AT = Instant.parse("2026-11-25T03:00:00Z");

  @Mock private OAuth2UserService<OAuth2UserRequest, OAuth2User> userInfoClient;
  @Mock private SocialLoginService socialLoginService;

  private SocialOAuth2UserService service;

  @BeforeEach
  void setUp() {
    service = new SocialOAuth2UserService(userInfoClient, socialLoginService);
  }

  private static OAuth2UserRequest requestFor(String registrationId) {
    ClientRegistration registration =
        ClientRegistration.withRegistrationId(registrationId)
            .clientId("client-id")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .authorizationUri("https://auth.example.com/authorize")
            .tokenUri("https://auth.example.com/token")
            .userInfoUri("https://auth.example.com/userinfo")
            .userNameAttributeName("id")
            .build();
    OAuth2AccessToken token =
        new OAuth2AccessToken(
            OAuth2AccessToken.TokenType.BEARER, "token", ISSUED_AT, ISSUED_AT.plusSeconds(60));
    return new OAuth2UserRequest(registration, token);
  }

  private static OAuth2User providerUser(Map<String, Object> attributes) {
    return new DefaultOAuth2User(List.of(), attributes, "id");
  }

  @Test
  @DisplayName("카카오 응답을 해석해 로그인하고, 서비스 사용자 id와 첫 로그인 여부를 담은 principal 을 돌려준다")
  void loadUser_kakao_returnsServiceUserWithNewUserFlag() {
    // given
    OAuth2UserRequest request = requestFor("kakao");
    given(userInfoClient.loadUser(request))
        .willReturn(
            providerUser(
                Map.of("id", 4012345678L, "kakao_account", Map.of("profile", Map.of("nickname", "친구")))));
    SocialProfile expectedProfile =
        new SocialProfile(SocialProvider.KAKAO, "4012345678", "친구", null);
    given(socialLoginService.login(expectedProfile)).willReturn(new SocialLoginResult(42L, true));

    // when
    OAuth2User user = service.loadUser(request);

    // then
    assertThat(user).isEqualTo(new SocialLoginUser(42L, true));
    assertThat(user.getName()).isEqualTo("42");
  }

  @Test
  @DisplayName("이미 가입한 계정이면 newUser=false 인 principal 을 돌려준다")
  void loadUser_existingAccount_returnsNotNewUser() {
    // given
    OAuth2UserRequest request = requestFor("google");
    given(userInfoClient.loadUser(request))
        .willReturn(providerUser(Map.of("id", "x", "sub", "g-1", "name", "구글")));
    given(socialLoginService.login(new SocialProfile(SocialProvider.GOOGLE, "g-1", "구글", null)))
        .willReturn(new SocialLoginResult(7L, false));

    // when
    OAuth2User user = service.loadUser(request);

    // then
    assertThat(user).isEqualTo(new SocialLoginUser(7L, false));
  }

  @Test
  @DisplayName("제공자 응답에 식별자가 없으면 invalid_user_info 로 실패하고 사용자를 만들지 않는다")
  void loadUser_missingIdentifier_failsWithoutLogin() {
    // given
    OAuth2UserRequest request = requestFor("google");
    given(userInfoClient.loadUser(any())).willReturn(providerUser(Map.of("id", "x", "name", "구글")));

    // when, then
    assertThatThrownBy(() -> service.loadUser(request))
        .isInstanceOf(OAuth2AuthenticationException.class)
        .extracting(e -> ((OAuth2AuthenticationException) e).getError().getErrorCode())
        .isEqualTo(OAuth2ProfileExtractor.INVALID_USER_INFO);
    verifyNoInteractions(socialLoginService);
  }

  @Test
  @DisplayName("가입/조회 중 서버 오류가 나면 원인을 담은 server_error 인증 실패로 바꿔 실패 핸들러로 가게 한다")
  void loadUser_loginServerError_wrappedAsServerError() {
    // given
    OAuth2UserRequest request = requestFor("kakao");
    given(userInfoClient.loadUser(request)).willReturn(providerUser(Map.of("id", 4012345678L)));
    IllegalStateException dbDown = new IllegalStateException("DB down");
    given(socialLoginService.login(any())).willThrow(dbDown);

    // when, then
    assertThatThrownBy(() -> service.loadUser(request))
        .isInstanceOf(OAuth2AuthenticationException.class)
        .hasCause(dbDown)
        .extracting(e -> ((OAuth2AuthenticationException) e).getError().getErrorCode())
        .isEqualTo(SocialOAuth2UserService.SERVER_ERROR);
  }
}
