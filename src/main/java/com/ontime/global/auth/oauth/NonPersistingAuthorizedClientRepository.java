package com.ontime.global.auth.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;

/**
 * 소셜 로그인 뒤 제공자 토큰을 저장하지 않는 저장소.
 *
 * <p>기본 저장소는 로그인마다 제공자 access/refresh token 을 서버 메모리에 남기고 지우지 않는다. 이 서비스는 로그인 뒤 제공자
 * API를 부르지 않으므로 그 토큰은 쓰이지 않고, 사용자 수만큼 쌓이며 민감한 값만 남는다. 그래서 받은 토큰은 사용자 정보 조회에만 쓰고
 * 버린다.
 */
public class NonPersistingAuthorizedClientRepository implements OAuth2AuthorizedClientRepository {

  @Override
  public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
      String clientRegistrationId, Authentication principal, HttpServletRequest request) {
    return null;
  }

  @Override
  public void saveAuthorizedClient(
      OAuth2AuthorizedClient authorizedClient,
      Authentication principal,
      HttpServletRequest request,
      HttpServletResponse response) {
    // 저장하지 않는다.
  }

  @Override
  public void removeAuthorizedClient(
      String clientRegistrationId,
      Authentication principal,
      HttpServletRequest request,
      HttpServletResponse response) {
    // 저장한 것이 없다.
  }
}
