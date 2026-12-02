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
 *       있으면 공백뿐인 것으로 본다.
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
