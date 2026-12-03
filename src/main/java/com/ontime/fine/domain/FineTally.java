package com.ontime.fine.domain;

import com.ontime.group.domain.FineType;

/**
 * 한 사용자의 원장 행을 모아 요약 값을 계산한다. 원장 행이 아니라 집계 결과를 받는 계산용 객체다. (엔티티 아님, 저장하지 않음)
 *
 * <ul>
 *   <li>잔액은 저장하지 않고 계산한다: {@code CHARGE 합 − WAIVE 합 − PAYMENT 합}
 *   <li>지각/결석 횟수는 CHARGE 행의 사유로 센다. 면제된 CHARGE 는 횟수(지각, 결석, 벌칙)에서 뺀다. 금액은 부과 금액에
 *       그대로 넣고 면제 금액으로 빼므로 잔액은 같다.
 *   <li>벌칙 횟수는 벌칙(TEXT) 회차의 CHARGE 만 센다. 금액(0)으로 2배를 나타낼 수 없으므로 사유의 배수로 환산한다. (지각 1회,
 *       결석 2회) TEXT 여부는 그룹의 현재 값이 아니라 회차에 복사된 규칙(스냅샷)으로 본다.
 * </ul>
 */
public class FineTally {

  private long lateCount;
  private long absentCount;
  private long penaltyCount;
  private long chargedAmount;
  private long waivedAmount;
  private long paidAmount;

  /**
   * 같은 (유형, 사유, 회차 벌금 유형) 원장 행 묶음을 더한다.
   *
   * @param reason CHARGE 의 사유. CHARGE 가 아니면 null
   * @param meetingFineType 행이 가리키는 회차의 벌금 유형(스냅샷). 회차가 없는 행(PAYMENT)이면 null
   * @param waived 면제된 CHARGE 묶음인지. CHARGE 가 아니면 무시한다
   * @param count 행 수
   * @param amountSum 금액 합(원)
   */
  public void add(
      FineLedgerType type,
      ChargeReason reason,
      FineType meetingFineType,
      boolean waived,
      long count,
      long amountSum) {
    switch (type) {
      case CHARGE -> addCharge(reason, meetingFineType, waived, count, amountSum);
      case WAIVE -> waivedAmount = Math.addExact(waivedAmount, amountSum);
      case PAYMENT -> paidAmount = Math.addExact(paidAmount, amountSum);
    }
  }

  private void addCharge(
      ChargeReason reason, FineType meetingFineType, boolean waived, long count, long amountSum) {
    if (reason == null) {
      // chk_fine_ledger_charge 가 막으므로 DB에서는 나올 수 없다
      throw new IllegalStateException("사유가 없는 CHARGE 원장 행입니다.");
    }
    chargedAmount = Math.addExact(chargedAmount, amountSum);
    if (waived) {
      return;
    }
    switch (reason) {
      case LATE -> lateCount = Math.addExact(lateCount, count);
      case ABSENT -> absentCount = Math.addExact(absentCount, count);
    }
    if (meetingFineType == FineType.TEXT) {
      penaltyCount = Math.addExact(penaltyCount, Math.multiplyExact(count, reason.multiplier()));
    }
  }

  public long lateCount() {
    return lateCount;
  }

  public long absentCount() {
    return absentCount;
  }

  public long penaltyCount() {
    return penaltyCount;
  }

  public long chargedAmount() {
    return chargedAmount;
  }

  public long waivedAmount() {
    return waivedAmount;
  }

  public long paidAmount() {
    return paidAmount;
  }

  /** {@code CHARGE 합 − WAIVE 합 − PAYMENT 합}. */
  public long balance() {
    return Math.subtractExact(Math.subtractExact(chargedAmount, waivedAmount), paidAmount);
  }
}
