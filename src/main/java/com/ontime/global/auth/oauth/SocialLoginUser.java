package com.ontime.global.auth.oauth;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.OAuth2User;

/**
 * 소셜 로그인에 성공한 사용자. 성공 핸들러가 서비스 사용자 id와 첫 로그인 여부를 꺼내 쓴다.
 *
 * <p>제공자의 원본 속성(이름, 사진 등)은 필요한 값을 이미 사용자에 저장했으므로 들고 다니지 않는다.
 */
public record SocialLoginUser(Long userId, boolean newUser) implements OAuth2User {

  @Override
  public String getName() {
    return String.valueOf(userId);
  }

  @Override
  public Map<String, Object> getAttributes() {
    return Map.of();
  }

  @Override
  public Collection<? extends GrantedAuthority> getAuthorities() {
    return List.of();
  }
}
