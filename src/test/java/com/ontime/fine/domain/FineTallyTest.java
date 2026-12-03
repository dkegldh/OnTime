package com.ontime.fine.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.group.domain.FineType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 벌금 요약 계산. 기대값은 손으로 계산한 상수. */
class FineTallyTest {

  @Test
  @DisplayName("MONEY 회차의 지각 2건(6,000원)과 결석 1건(6,000원)은 부과 12,000원, 잔액 12,000원이고 벌칙 횟수는 0이다")
  void add_moneyCharges_sumsAmountAndCountsWithoutPenalty() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.MONEY, false, 2, 6000);
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.MONEY, false, 1, 6000);

    // then
    assertThat(tally.lateCount()).isEqualTo(2);
    assertThat(tally.absentCount()).isEqualTo(1);
    assertThat(tally.chargedAmount()).isEqualTo(12000);
    assertThat(tally.balance()).isEqualTo(12000);
    assertThat(tally.penaltyCount()).isZero();
  }

  @Test
  @DisplayName("TEXT 회차의 지각 2건 + 결석 1건은 벌칙 4회다 (결석 1건 = 벌칙 2회)")
  void add_textCharges_countsAbsentAsTwoPenalties() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.TEXT, false, 2, 0);
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.TEXT, false, 1, 0);

    // then
    assertThat(tally.penaltyCount()).isEqualTo(4);
    assertThat(tally.lateCount()).isEqualTo(2);
    assertThat(tally.absentCount()).isEqualTo(1);
    assertThat(tally.chargedAmount()).isZero();
  }

  @Test
  @DisplayName("결석 1건만 있는 TEXT 회차는 벌칙 2회다")
  void add_singleTextAbsent_isTwoPenalties() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.TEXT, false, 1, 0);

    // then
    assertThat(tally.penaltyCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("벌칙 횟수는 TEXT 회차의 CHARGE만 센다. MONEY 회차 결석은 벌칙에 더하지 않는다")
  void add_mixedSnapshots_countsPenaltyOnlyForTextMeetings() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.MONEY, false, 1, 6000);
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.TEXT, false, 1, 0);

    // then
    assertThat(tally.penaltyCount()).isEqualTo(1);
    assertThat(tally.absentCount()).isEqualTo(1);
    assertThat(tally.lateCount()).isEqualTo(1);
    assertThat(tally.chargedAmount()).isEqualTo(6000);
  }

  @Test
  @DisplayName("잔액은 부과 − 면제 − 납부다: 9,000 − 3,000 − 2,000 = 4,000")
  void balance_isChargeMinusWaiveMinusPayment() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.MONEY, false, 1, 3000);
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.MONEY, false, 1, 6000);
    tally.add(FineLedgerType.WAIVE, null, FineType.MONEY, false, 1, 3000);
    tally.add(FineLedgerType.PAYMENT, null, null, false, 1, 2000);

    // then
    assertThat(tally.waivedAmount()).isEqualTo(3000);
    assertThat(tally.paidAmount()).isEqualTo(2000);
    assertThat(tally.chargedAmount()).isEqualTo(9000);
    assertThat(tally.balance()).isEqualTo(4000);
  }

  @Test
  @DisplayName("WAIVE/PAYMENT는 지각·결석·벌칙 횟수에 더하지 않는다")
  void add_waiveAndPayment_doNotChangeCounts() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.WAIVE, null, FineType.TEXT, false, 1, 0);
    tally.add(FineLedgerType.PAYMENT, null, null, false, 1, 1000);

    // then
    assertThat(tally.lateCount()).isZero();
    assertThat(tally.absentCount()).isZero();
    assertThat(tally.penaltyCount()).isZero();
    assertThat(tally.chargedAmount()).isZero();
  }

  @Test
  @DisplayName("원장 행이 없으면 모든 값이 0이다")
  void new_withoutRows_allZero() {
    // given, when
    FineTally tally = new FineTally();

    // then
    assertThat(tally.lateCount()).isZero();
    assertThat(tally.absentCount()).isZero();
    assertThat(tally.penaltyCount()).isZero();
    assertThat(tally.chargedAmount()).isZero();
    assertThat(tally.waivedAmount()).isZero();
    assertThat(tally.paidAmount()).isZero();
    assertThat(tally.balance()).isZero();
  }

  @Test
  @DisplayName("사유가 없는 CHARGE는 계산하지 않고 IllegalStateException을 던진다")
  void add_chargeWithoutReason_throwsAndKeepsTally() {
    // given
    FineTally tally = new FineTally();

    // when, then
    assertThatThrownBy(() -> tally.add(FineLedgerType.CHARGE, null, FineType.MONEY, false, 1, 3000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("사유가 없는 CHARGE");
    assertThat(tally.chargedAmount()).isZero();
    assertThat(tally.balance()).isZero();
  }

  // ---- 면제된 CHARGE ----

  @Test
  @DisplayName("면제된 CHARGE는 지각·결석 횟수에서 빠지지만 부과 금액에는 들어가고, 면제 금액으로 빠져 잔액이 맞는다")
  void add_waivedMoneyCharges_excludedFromCountsButAmountsBalance() {
    // given: 지각 2건(그중 1건 면제) + 결석 1건(면제). 부과 3,000×2 + 6,000 = 12,000, 면제 3,000 + 6,000 = 9,000
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.MONEY, false, 1, 3000);
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.MONEY, true, 1, 3000);
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.MONEY, true, 1, 6000);
    tally.add(FineLedgerType.WAIVE, null, FineType.MONEY, false, 2, 9000);

    // then
    assertThat(tally.lateCount()).isEqualTo(1);
    assertThat(tally.absentCount()).isZero();
    assertThat(tally.chargedAmount()).isEqualTo(12000);
    assertThat(tally.waivedAmount()).isEqualTo(9000);
    assertThat(tally.balance()).isEqualTo(3000);
  }

  @Test
  @DisplayName("벌칙(TEXT) 회차의 면제된 결석은 벌칙 횟수에서 2회 빠진다: 지각 1 + 결석 1(면제) → 벌칙 1회")
  void add_waivedTextAbsent_excludedFromPenaltyCount() {
    // given
    FineTally tally = new FineTally();

    // when
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.TEXT, false, 1, 0);
    tally.add(FineLedgerType.CHARGE, ChargeReason.ABSENT, FineType.TEXT, true, 1, 0);

    // then
    assertThat(tally.penaltyCount()).isEqualTo(1);
    assertThat(tally.lateCount()).isEqualTo(1);
    assertThat(tally.absentCount()).isZero();
  }

  @Test
  @DisplayName("면제 여부는 CHARGE에만 쓴다: WAIVE·PAYMENT 행에 true가 와도 금액 계산은 같다")
  void add_waivedFlagOnNonCharge_ignored() {
    // given
    FineTally tally = new FineTally();
    tally.add(FineLedgerType.CHARGE, ChargeReason.LATE, FineType.MONEY, false, 1, 3000);

    // when
    tally.add(FineLedgerType.WAIVE, null, FineType.MONEY, true, 1, 1000);
    tally.add(FineLedgerType.PAYMENT, null, null, true, 1, 500);

    // then
    assertThat(tally.waivedAmount()).isEqualTo(1000);
    assertThat(tally.paidAmount()).isEqualTo(500);
    assertThat(tally.balance()).isEqualTo(1500);
    assertThat(tally.lateCount()).isEqualTo(1);
  }
}
