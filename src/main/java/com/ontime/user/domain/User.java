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
   * </ul>
   */
  public void changeNickname(String nickname) {
    if (nickname == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    String stripped = NicknameCharacters.stripInvisible(nickname);
    int length = stripped.codePointCount(0, stripped.length());
    if (length == 0
        || length > NICKNAME_MAX_LENGTH
        || NicknameCharacters.containsUnstorable(stripped)
        || NicknameCharacters.isBlankOrInvisible(stripped)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    this.nickname = stripped;
  }
}
