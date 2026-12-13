package com.ontime.fine.dto;

import com.ontime.fine.domain.FineTally;
import org.jspecify.annotations.Nullable;

/**
 * 벌금 요약의 사용자 한 명.
 *
 * @param profileImageUrl 프로필 이미지. 없으면 null
 * @param currentMember 지금 그룹 멤버인지. 나갔지만 원장 행이 남은 사용자는 false
 * @param penaltyCount 벌칙(TEXT) 회차의 벌칙 횟수. 지각 1회, 결석 2회로 환산
 * @param balance {@code chargedAmount − waivedAmount − paidAmount}
 */
public record MemberFineSummary(
    Long userId,
    String nickname,
    @Nullable String profileImageUrl,
    boolean currentMember,
    long lateCount,
    long absentCount,
    long penaltyCount,
    long chargedAmount,
    long waivedAmount,
    long paidAmount,
    long balance) {

  public static MemberFineSummary of(
      Long userId,
      String nickname,
      String profileImageUrl,
      boolean currentMember,
      FineTally tally) {
    return new MemberFineSummary(
        userId,
        nickname,
        profileImageUrl,
        currentMember,
        tally.lateCount(),
        tally.absentCount(),
        tally.penaltyCount(),
        tally.chargedAmount(),
        tally.waivedAmount(),
        tally.paidAmount(),
        tally.balance());
  }
}
