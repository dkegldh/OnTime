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
import java.util.Set;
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

  /** 한글 채움 문자: 초성·중성 채움, 호환 채움, 반각 채움. 글자처럼 취급되지만 보이지 않는다. */
  private static final Set<Integer> HANGUL_FILLERS = Set.of(0x115F, 0x1160, 0x3164, 0xFFA0);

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
   * 사용자가 직접 입력한 닉네임으로 바꾼다. 앞뒤 공백을 지운 뒤 1~{@value #NICKNAME_MAX_LENGTH}자(코드 포인트 기준)여야 하고,
   * 아니면 {@code VALIDATION_FAILED} 로 거절하고 닉네임을 바꾸지 않는다.
   *
   * <ul>
   *   <li>길면 자르지 않는다. 소셜 닉네임(초깃값)과 달리 사용자가 입력한 값을 몰래 바꾸지 않기 위해서다.
   *   <li>길이는 DB {@code VARCHAR(n)} 처럼 코드 포인트로 센다(이모지 1개 = 1자).
   *   <li>제어 문자(NUL, 가운데 줄바꿈 등)나 짝이 맞지 않는 서로게이트가 있으면 거절한다. PostgreSQL 은 NUL 을 저장하지 못해
   *       500 이 되고, 짝 없는 서로게이트는 UTF-8 로 바꿀 수 없어 저장 값이 응답과 달라진다.
   *   <li>보이는 글자 없이 공백·폭 없는 문자·한글 채움 문자로만 되어 있으면 공백뿐인 것으로 보고 거절한다.
   * </ul>
   */
  public void changeNickname(String nickname) {
    if (nickname == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    String stripped = nickname.strip();
    int length = stripped.codePointCount(0, stripped.length());
    if (length == 0
        || length > NICKNAME_MAX_LENGTH
        || stripped.codePoints().anyMatch(User::isUnstorable)
        || stripped.codePoints().allMatch(User::isInvisible)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    this.nickname = stripped;
  }

  /** 제어 문자(C0, DEL, C1) 또는 짝이 맞지 않는 서로게이트. ({@code codePoints()} 는 짝 없는 서로게이트를 그대로 돌려준다) */
  private static boolean isUnstorable(int codePoint) {
    return Character.isISOControl(codePoint)
        || Character.getType(codePoint) == Character.SURROGATE;
  }

  /** 공백(NBSP, 전각 공백 포함), 폭 없는 문자(U+200B 등 서식 문자), 한글 채움 문자. */
  private static boolean isInvisible(int codePoint) {
    return Character.isWhitespace(codePoint)
        || Character.isSpaceChar(codePoint)
        || Character.getType(codePoint) == Character.FORMAT
        || HANGUL_FILLERS.contains(codePoint);
  }
}
