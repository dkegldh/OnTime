package com.ontime.user.dto;

import com.ontime.user.domain.NicknameCharacters;
import com.ontime.user.domain.SocialAccount;
import com.ontime.user.domain.SocialProvider;
import com.ontime.user.domain.User;
import java.util.Objects;

/**
 * 소셜 제공자에서 받은 사용자 정보를 저장할 수 있는 값으로 정리한 것.
 *
 * <ul>
 *   <li>닉네임: 저장할 수 없는 문자(제어 문자, 짝 없는 서로게이트)를 지우고, 앞뒤의 공백과 보이지 않는 문자를 지운 뒤
 *       {@link User#NICKNAME_MAX_LENGTH} 자(코드 포인트 기준)로 자른다. 결과가 비었거나 보이지 않는 문자뿐이면 {@link
 *       #DEFAULT_NICKNAME}. 사용자가 입력한 값이 아니라 초깃값이므로 거절하지 않고 정리한다. (판정 기준은 {@link
 *       NicknameCharacters})
 *   <li>프로필 이미지 URL: 없거나 공백이거나 {@link User#PROFILE_IMAGE_URL_MAX_LENGTH} 자를 넘으면 null.
 *   <li>제공자 사용자 식별자: 없거나 공백이거나 너무 길면 {@link IllegalArgumentException}. (같은 사용자를 다시 찾을 수 없음)
 * </ul>
 */
public record SocialProfile(
    SocialProvider provider, String providerUserId, String nickname, String profileImageUrl) {

  /** 제공자가 닉네임을 주지 않았을 때(카카오 닉네임 동의 거부 등) 쓰는 닉네임. */
  public static final String DEFAULT_NICKNAME = "사용자";

  public static SocialProfile of(
      SocialProvider provider, String providerUserId, String rawNickname, String rawImageUrl) {
    Objects.requireNonNull(provider, "provider");
    if (providerUserId == null
        || providerUserId.isBlank()
        || providerUserId.length() > SocialAccount.PROVIDER_USER_ID_MAX_LENGTH) {
      throw new IllegalArgumentException("제공자 사용자 식별자가 올바르지 않습니다: " + provider);
    }
    return new SocialProfile(
        provider, providerUserId, normalizeNickname(rawNickname), normalizeImageUrl(rawImageUrl));
  }

  private static String normalizeNickname(String raw) {
    if (raw == null) {
      return DEFAULT_NICKNAME;
    }
    // NUL 은 PostgreSQL 에 저장할 수 없어 가입 트랜잭션이 실패한다. 제공자 닉네임은 그대로라 다시 시도해도 계속 실패하므로 지운다.
    String cleaned = NicknameCharacters.stripInvisible(NicknameCharacters.removeUnstorable(raw));
    String nickname = truncateToMaxLength(cleaned);
    // 자른 뒤에 본다. 앞의 보이지 않는 문자는 이미 지웠지만, 지우지 않는 태그 문자가 앞 20자를 모두 차지할 수 있다.
    return NicknameCharacters.isBlankOrInvisible(nickname) ? DEFAULT_NICKNAME : nickname;
  }

  /**
   * {@link User#NICKNAME_MAX_LENGTH} 자(코드 포인트)로 자르고, 잘린 끝의 공백과 보이지 않는 문자를 지운다. PostgreSQL
   * {@code VARCHAR(n)} 은 코드 포인트 수로 센다. {@code String.length} 로 자르면 이모지(서로게이트 쌍)가 반으로 갈린다.
   */
  private static String truncateToMaxLength(String text) {
    if (text.codePointCount(0, text.length()) <= User.NICKNAME_MAX_LENGTH) {
      return text;
    }
    int end = text.offsetByCodePoints(0, User.NICKNAME_MAX_LENGTH);
    return NicknameCharacters.stripInvisible(text.substring(0, end));
  }

  private static String normalizeImageUrl(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String stripped = raw.strip();
    // 잘린 URL은 쓸모가 없으므로 자르지 않고 버린다. (URL은 ASCII라 length 가 문자 수와 같음)
    return stripped.length() <= User.PROFILE_IMAGE_URL_MAX_LENGTH ? stripped : null;
  }
}
