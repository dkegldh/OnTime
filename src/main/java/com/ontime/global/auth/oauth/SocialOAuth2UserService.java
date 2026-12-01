package com.ontime.global.auth.oauth;

import com.ontime.user.dto.SocialLoginResult;
import com.ontime.user.dto.SocialProfile;
import com.ontime.user.service.SocialLoginService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Component;

/**
 * OAuth2 로그인의 사용자 정보 단계. 제공자의 userinfo 응답을 받아 서비스 사용자로 바꾼다.
 *
 * <p>userinfo 호출은 Spring 기본 구현({@link DefaultOAuth2UserService})에 맡기고, 그 결과를 해석해 사용자를 찾거나 만든다.
 */
@Component
public class SocialOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

  private final OAuth2UserService<OAuth2UserRequest, OAuth2User> userInfoClient;
  private final SocialLoginService socialLoginService;

  @Autowired
  public SocialOAuth2UserService(SocialLoginService socialLoginService) {
    this(new DefaultOAuth2UserService(), socialLoginService);
  }

  SocialOAuth2UserService(
      OAuth2UserService<OAuth2UserRequest, OAuth2User> userInfoClient,
      SocialLoginService socialLoginService) {
    this.userInfoClient = userInfoClient;
    this.socialLoginService = socialLoginService;
  }

  @Override
  public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
    OAuth2User providerUser = userInfoClient.loadUser(userRequest);
    SocialProfile profile =
        OAuth2ProfileExtractor.extract(
            userRequest.getClientRegistration().getRegistrationId(),
            providerUser.getAttributes());
    SocialLoginResult result = socialLoginService.login(profile);
    return new SocialLoginUser(result.userId(), result.newUser());
  }
}
