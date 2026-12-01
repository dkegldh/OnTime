package com.ontime.global.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.user.domain.SocialProvider;
import com.ontime.user.dto.SocialProfile;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;

class OAuth2ProfileExtractorTest {

  private static Map<String, Object> kakaoAttributes(Object id, Map<String, Object> profile) {
    Map<String, Object> attributes = new HashMap<>();
    attributes.put("id", id);
    attributes.put("kakao_account", Map.of("profile", profile));
    return attributes;
  }

  @Test
  @DisplayName("구글 응답의 sub, name, picture 를 식별자, 닉네임, 프로필 이미지로 쓴다")
  void extract_google_mapsSubNamePicture() {
    // given
    Map<String, Object> attributes =
        Map.of(
            "sub", "109876543210",
            "name", "김온타임",
            "picture", "https://lh3.googleusercontent.com/a/photo");

    // when
    SocialProfile profile = OAuth2ProfileExtractor.extract("google", attributes);

    // then
    assertThat(profile)
        .isEqualTo(
            new SocialProfile(
                SocialProvider.GOOGLE,
                "109876543210",
                "김온타임",
                "https://lh3.googleusercontent.com/a/photo"));
  }

  @Test
  @DisplayName("카카오 응답의 숫자 id(Long)와 kakao_account.profile 의 닉네임, 이미지를 쓴다")
  void extract_kakaoWithLongId_mapsIdAndProfile() {
    // given
    Map<String, Object> attributes =
        kakaoAttributes(
            4012345678L,
            Map.of(
                "nickname", "카카오친구",
                "profile_image_url", "https://k.kakaocdn.net/img.jpg"));

    // when
    SocialProfile profile = OAuth2ProfileExtractor.extract("kakao", attributes);

    // then
    assertThat(profile)
        .isEqualTo(
            new SocialProfile(
                SocialProvider.KAKAO, "4012345678", "카카오친구", "https://k.kakaocdn.net/img.jpg"));
  }

  @Test
  @DisplayName("카카오 id가 Integer로 파싱돼도 같은 문자열 식별자가 된다")
  void extract_kakaoWithIntegerId_sameIdentifier() {
    // when
    SocialProfile profile =
        OAuth2ProfileExtractor.extract("kakao", kakaoAttributes(12345, Map.of()));

    // then
    assertThat(profile.providerUserId()).isEqualTo("12345");
  }

  @Test
  @DisplayName("카카오 닉네임 동의를 거부해 kakao_account 가 없으면 기본 닉네임, 이미지 null")
  void extract_kakaoWithoutAccount_defaultNicknameAndNoImage() {
    // when
    SocialProfile profile = OAuth2ProfileExtractor.extract("kakao", Map.of("id", 777L));

    // then
    assertThat(profile.nickname()).isEqualTo("사용자");
    assertThat(profile.profileImageUrl()).isNull();
  }

  @Test
  @DisplayName("카카오 프로필 동의를 거부해 kakao_account 에 profile 이 없으면 기본 닉네임, 이미지 null")
  void extract_kakaoAccountWithoutProfile_defaultNicknameAndNoImage() {
    // given
    Map<String, Object> attributes =
        Map.of("id", 777L, "kakao_account", Map.of("profile_nickname_needs_agreement", true));

    // when
    SocialProfile profile = OAuth2ProfileExtractor.extract("kakao", attributes);

    // then
    assertThat(profile.nickname()).isEqualTo("사용자");
    assertThat(profile.profileImageUrl()).isNull();
  }

  @Test
  @DisplayName("카카오 응답에 id 가 없으면 invalid_user_info 로 실패한다")
  void extract_kakaoWithoutId_failsWithInvalidUserInfo() {
    // given
    Map<String, Object> attributes =
        Map.of("kakao_account", Map.of("profile", Map.of("nickname", "친구")));

    // when, then
    assertThatThrownBy(() -> OAuth2ProfileExtractor.extract("kakao", attributes))
        .isInstanceOf(OAuth2AuthenticationException.class)
        .extracting(e -> ((OAuth2AuthenticationException) e).getError().getErrorCode())
        .isEqualTo(OAuth2ProfileExtractor.INVALID_USER_INFO);
  }

  @Test
  @DisplayName("구글 sub 가 없으면 invalid_user_info 로 로그인을 실패시킨다")
  void extract_googleWithoutSub_failsWithInvalidUserInfo() {
    assertThatThrownBy(() -> OAuth2ProfileExtractor.extract("google", Map.of("name", "이름")))
        .isInstanceOf(OAuth2AuthenticationException.class)
        .extracting(e -> ((OAuth2AuthenticationException) e).getError().getErrorCode())
        .isEqualTo(OAuth2ProfileExtractor.INVALID_USER_INFO);
  }

  @Test
  @DisplayName("카카오 id가 숫자나 문자열이 아니면(예: 실수) invalid_user_info 로 실패한다")
  void extract_kakaoWithNonIntegralId_failsWithInvalidUserInfo() {
    assertThatThrownBy(
            () -> OAuth2ProfileExtractor.extract("kakao", kakaoAttributes(1.5, Map.of())))
        .isInstanceOf(OAuth2AuthenticationException.class)
        .extracting(e -> ((OAuth2AuthenticationException) e).getError().getErrorCode())
        .isEqualTo(OAuth2ProfileExtractor.INVALID_USER_INFO);
  }

  @Test
  @DisplayName("지원하지 않는 제공자는 unsupported_provider 로 실패한다")
  void extract_unknownRegistration_failsWithUnsupportedProvider() {
    assertThatThrownBy(() -> OAuth2ProfileExtractor.extract("naver", Map.of("id", "1")))
        .isInstanceOf(OAuth2AuthenticationException.class)
        .extracting(e -> ((OAuth2AuthenticationException) e).getError().getErrorCode())
        .isEqualTo(OAuth2ProfileExtractor.UNSUPPORTED_PROVIDER);
  }
}
