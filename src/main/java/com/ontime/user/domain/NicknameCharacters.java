package com.ontime.user.domain;

import java.util.Set;

/**
 * 닉네임 문자 판정. 사용자가 직접 바꾸는 닉네임({@link User#changeNickname})과 소셜 첫 가입의 초깃값({@code
 * SocialProfile})이 같은 기준을 쓰도록 한 곳에 둔다.
 *
 * <ul>
 *   <li>저장할 수 없는 문자: 제어 문자(C0, DEL, C1)와 짝이 맞지 않는 서로게이트. PostgreSQL 은 NUL 을 저장하지 못하고(가입·변경
 *       트랜잭션 실패), 짝 없는 서로게이트는 UTF-8 로 바꿀 수 없어 저장 값이 원래 값과 달라진다.
 *   <li>보이지 않는 문자: 공백(NBSP, 전각 공백 포함), 폭 없는 문자(U+200B 등 서식 문자), 한글 채움 문자. 닉네임이 이것만으로 되어
 *       있으면 공백뿐인 것으로 본다. 앞뒤에 붙은 것은 {@link #stripInvisible} 로 지운다.
 * </ul>
 *
 * <p>규칙을 어떻게 적용할지(거절할지, 지우고 기본값을 쓸지)는 부르는 쪽이 정한다.
 */
public final class NicknameCharacters {

  /** 한글 채움 문자: 초성·중성 채움, 호환 채움, 반각 채움. 글자처럼 취급되지만 보이지 않는다. */
  private static final Set<Integer> HANGUL_FILLERS = Set.of(0x115F, 0x1160, 0x3164, 0xFFA0);

  private NicknameCharacters() {}

  /** 저장할 수 없는 문자가 하나라도 있으면 true. ({@code codePoints()} 는 짝 없는 서로게이트를 그대로 돌려준다) */
  public static boolean containsUnstorable(String text) {
    return text.codePoints().anyMatch(NicknameCharacters::isUnstorable);
  }

  /** 저장할 수 없는 문자를 지운 문자열. 정상 서로게이트 쌍(이모지 등)은 하나의 코드 포인트라 그대로 남는다. */
  public static String removeUnstorable(String text) {
    StringBuilder result = new StringBuilder(text.length());
    text.codePoints().filter(cp -> !isUnstorable(cp)).forEach(result::appendCodePoint);
    return result.toString();
  }

  /** 비었거나 보이지 않는 문자로만 되어 있으면 true. */
  public static boolean isBlankOrInvisible(String text) {
    return text.codePoints().allMatch(NicknameCharacters::isInvisible);
  }

  /**
   * 앞뒤의 보이지 않는 문자를 지운다. {@code String.strip()} 이 남기는 NBSP, BOM(U+FEFF), 폭 없는 공백(U+200B), 한글 채움 문자도
   * 지운다. 가운데의 보이지 않는 문자(예: {@code "지각\u00A0대장"})는 그대로 둔다.
   *
   * <p>태그 문자(U+E0000~U+E007F)는 지우지 않는다. 잉글랜드·스코틀랜드 깃발 같은 이모지는 검은 깃발 뒤에 태그 문자가 붙은
   * 것이라, 끝의 태그 문자를 지우면 다른 이모지(검은 깃발)로 바뀐다.
   *
   * <p>숫자 앞에 붙는 기호(아랍 숫자 기호 U+0600 등, 유니코드 Prepended_Concatenation_Mark)도 지우지 않는다. 서식 문자(Cf)로
   * 분류되지만 뒤의 숫자와 함께 화면에 보이고, 원래 문자열 맨 앞에 오므로 지우면 보이는 글자가 사라진다. 이 기호만 있고 숫자가
   * 없으면 {@link #isBlankOrInvisible} 은 보이지 않는 문자뿐으로 본다(#46 부터의 판정 그대로).
   */
  public static String stripInvisible(String text) {
    int start = 0;
    int end = text.length();
    while (start < end) {
      int codePoint = text.codePointAt(start);
      if (!isStrippable(codePoint)) {
        break;
      }
      start += Character.charCount(codePoint);
    }
    while (end > start) {
      int codePoint = text.codePointBefore(end);
      if (!isStrippable(codePoint)) {
        break;
      }
      end -= Character.charCount(codePoint);
    }
    return text.substring(start, end);
  }

  private static boolean isStrippable(int codePoint) {
    return isInvisible(codePoint) && !isTag(codePoint) && !isPrependedMark(codePoint);
  }

  private static boolean isTag(int codePoint) {
    return codePoint >= 0xE0000 && codePoint <= 0xE007F;
  }

  /** 숫자 앞에 붙는 보이는 서식 문자 (유니코드 Prepended_Concatenation_Mark). */
  private static boolean isPrependedMark(int codePoint) {
    return (codePoint >= 0x0600 && codePoint <= 0x0605)
        || codePoint == 0x06DD
        || codePoint == 0x070F
        // U+0890, U+0891 은 Unicode 14 문자라 Java 17(Unicode 13)에서는 미할당이다. JDK 를 올리면 효력이 생긴다.
        || codePoint == 0x0890
        || codePoint == 0x0891
        || codePoint == 0x08E2
        || codePoint == 0x110BD
        || codePoint == 0x110CD;
  }

  private static boolean isUnstorable(int codePoint) {
    return Character.isISOControl(codePoint)
        || Character.getType(codePoint) == Character.SURROGATE;
  }

  private static boolean isInvisible(int codePoint) {
    return Character.isWhitespace(codePoint)
        || Character.isSpaceChar(codePoint)
        || Character.getType(codePoint) == Character.FORMAT
        || HANGUL_FILLERS.contains(codePoint);
  }
}
