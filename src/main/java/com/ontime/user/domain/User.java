package com.ontime.user.domain;

import com.ontime.global.common.BaseTimeEntity;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseTimeEntity {

  public static final int NICKNAME_MAX_LENGTH = 20;
  public static final int PROFILE_IMAGE_URL_MAX_LENGTH = 255;

  // 닉네임 변경 거절 문구. 프론트가 그대로 보여주므로 필드 이름 접두어 없이 고칠 것만 말한다.

  public static final String NICKNAME_REQUIRED_MESSAGE = "닉네임을 입력해 주세요.";

  public static final String NICKNAME_TOO_LONG_MESSAGE =
      "닉네임은 " + NICKNAME_MAX_LENGTH + "자까지 쓸 수 있어요.";

  public static final String NICKNAME_UNSTORABLE_MESSAGE = "닉네임에 쓸 수 없는 문자가 있어요.";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = NICKNAME_MAX_LENGTH)
  private String nickname;

  @Column(length = PROFILE_IMAGE_URL_MAX_LENGTH)
  private String profileImageUrl;

  private User(String nickname, String profileImageUrl) {
    this.nickname = nickname;
    this.profileImageUrl = profileImageUrl;
  }

  public static User create(String nickname) {
    return new User(nickname, null);
  }

  /** 소셜 로그인으로 처음 가입한 사용자. 닉네임과 프로필 이미지는 제공자에서 받은 초깃값이다. */
  public static User create(String nickname, String profileImageUrl) {
    return new User(nickname, profileImageUrl);
  }

  /**
   * 사용자가 직접 입력한 닉네임으로 바꾼다. 앞뒤의 공백과 보이지 않는 문자(NBSP, BOM, 폭 없는 공백 등)를 지운 뒤
   * 1~{@value #NICKNAME_MAX_LENGTH}자(코드 포인트 기준)여야 하고, 아니면 {@code VALIDATION_FAILED} 로 거절하고 닉네임을 바꾸지
   * 않는다.
   *
   * <ul>
   *   <li>길면 자르지 않는다. 소셜 닉네임(초깃값)과 달리 사용자가 입력한 값을 몰래 바꾸지 않기 위해서다.
   *   <li>길이는 DB {@code VARCHAR(n)} 처럼 코드 포인트로 센다(이모지 1개 = 1자).
   *   <li>저장할 수 없는 문자(제어 문자, 짝 없는 서로게이트)가 있거나, 보이지 않는 문자로만 되어 있으면 거절한다. 판정 기준은
   *       {@link NicknameCharacters} (소셜 첫 가입의 초깃값과 같음).
   *   <li>거절 문구는 사유별로 다르다. 여러 사유에 걸리면 앞의 것 하나만 알린다.
   *       <ol>
   *         <li>앞뒤를 지운 뒤 비었음(공백·보이지 않는 문자뿐인 값 포함): {@link #NICKNAME_REQUIRED_MESSAGE}
   *         <li>저장할 수 없는 문자: {@link #NICKNAME_UNSTORABLE_MESSAGE}
   *         <li>남은 것이 보이지 않는 문자뿐(지우지 않는 태그 문자, 숫자 앞 기호): {@link
   *             #NICKNAME_REQUIRED_MESSAGE}
   *         <li>길이 초과: {@link #NICKNAME_TOO_LONG_MESSAGE}
   *       </ol>
   *       저장할 수 없는 문자를 길이보다 먼저 알려야 길이만 줄여 다시 거절당하지 않는다.
   * </ul>
   */
  public void changeNickname(String nickname) {
    if (nickname == null) {
      throw nicknameRejected(NICKNAME_REQUIRED_MESSAGE);
    }
    String stripped = NicknameCharacters.stripInvisible(nickname);
    if (stripped.isEmpty()) {
      throw nicknameRejected(NICKNAME_REQUIRED_MESSAGE);
    }
    if (NicknameCharacters.containsUnstorable(stripped)) {
      throw nicknameRejected(NICKNAME_UNSTORABLE_MESSAGE);
    }
    if (NicknameCharacters.isBlankOrInvisible(stripped)) {
      throw nicknameRejected(NICKNAME_REQUIRED_MESSAGE);
    }
    if (stripped.codePointCount(0, stripped.length()) > NICKNAME_MAX_LENGTH) {
      throw nicknameRejected(NICKNAME_TOO_LONG_MESSAGE);
    }
    this.nickname = stripped;
  }

  private static BusinessException nicknameRejected(String message) {
    return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
  }
}
