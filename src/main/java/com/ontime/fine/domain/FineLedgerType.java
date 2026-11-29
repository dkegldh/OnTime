package com.ontime.fine.domain;

/**
 * 원장 행 유형. 잔액은 저장하지 않고 {@code CHARGE 합 − WAIVE 합 − PAYMENT 합} 으로 계산한다.
 *
 * <p>지금은 CHARGE 만 만든다. WAIVE(면제, 원래 CHARGE 행을 참조)와 PAYMENT(납부)는 Phase 5에서 추가한다.
 */
public enum FineLedgerType {
  CHARGE,
  WAIVE,
  PAYMENT
}
