package com.ontime.global.auth.oauth;

import com.ontime.user.domain.SocialProvider;
import com.ontime.user.dto.SocialProfile;
import java.util.Map;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

/**
 * 제공자별 사용자 정보 응답(attributes)에서 식별자, 닉네임, 프로필 이미지를 꺼낸다.
 *
 * <ul>
 *   <li>구글(userinfo v3, scope {@code profile}): {@code sub}, {@code name}, {@code picture}
 *   <li>카카오(/v2/user/me): {@code id}, {@code kakao_account.profile.nickname}, {@code
 *       kakao_account.profile.profile_image_url}
 * </ul>
 *
 * 식별자가 없으면 같은 사용자를 다시 찾을 수 없으므로 로그인을 실패시킨다.
 */
public final class OAuth2ProfileExtractor {

  /** 지원하지 않는 제공자로 로그인 요청이 들어옴. */
  public static final String UNSUPPORTED_PROVIDER = "unsupported_provider";

  /** 제공자 응답에 사용자 식별자가 없거나 올바르지 않음. */
  public static final String INVALID_USER_INFO = "invalid_user_info";

  private OAuth2ProfileExtractor() {}

  public static SocialProfile extract(String registrationId, Map<String, Object> attributes) {
    SocialProvider provider = providerOf(registrationId);
    try {
      return switch (provider) {
        case GOOGLE -> google(attributes);
        case KAKAO -> kakao(attributes);
      };
    } catch (IllegalArgumentException e) {
      throw new OAuth2AuthenticationException(new OAuth2Error(INVALID_USER_INFO), e);
    }
  }

  private static SocialProvider providerOf(String registrationId) {
    if ("google".equals(registrationId)) {
      return SocialProvider.GOOGLE;
    }
    if ("kakao".equals(registrationId)) {
      return SocialProvider.KAKAO;
    }
    throw new OAuth2AuthenticationException(new OAuth2Error(UNSUPPORTED_PROVIDER));
  }

  private static SocialProfile google(Map<String, Object> attributes) {
    return SocialProfile.of(
        SocialProvider.GOOGLE,
        idOf(attributes.get("sub")),
        stringOf(attributes.get("name")),
        stringOf(attributes.get("picture")));
  }

  private static SocialProfile kakao(Map<String, Object> attributes) {
    Map<?, ?> profile = mapOf(mapOf(attributes.get("kakao_account")).get("profile"));
    return SocialProfile.of(
        SocialProvider.KAKAO,
        idOf(attributes.get("id")),
        stringOf(profile.get("nickname")),
        stringOf(profile.get("profile_image_url")));
  }

  /** 식별자는 문자열(구글) 또는 숫자(카카오, JSON 파싱 결과에 따라 Integer/Long)다. 그 밖의 타입은 없는 것으로 본다. */
  private static String idOf(Object value) {
    if (value instanceof String s) {
      return s;
    }
    if (value instanceof Integer || value instanceof Long) {
      return value.toString();
    }
    return null;
  }

  private static String stringOf(Object value) {
    return value instanceof String s ? s : null;
  }

  private static Map<?, ?> mapOf(Object value) {
    return value instanceof Map<?, ?> map ? map : Map.of();
  }
}
