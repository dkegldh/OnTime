package com.ontime.fine.domain;

import com.ontime.meeting.domain.AttendanceStatus;

/** 지각/결석 CHARGE 의 사유. 확정된 참석 상태 하나에 대응하고, 지각비의 몇 배를 매기는지 가진다. */
public enum ChargeReason {
  /** 지각 도착({@code LATE_ARRIVED}). 지각비 1배. */
  LATE(1),
  /** 결석({@code ABSENT}). 지각비 2배. */
  ABSENT(2);

  private final int multiplier;

  ChargeReason(int multiplier) {
    this.multiplier = multiplier;
  }

  /** 지각비({@code fine_amount})에 곱하는 배수. */
  public int multiplier() {
    return multiplier;
  }

  /**
   * 확정된 참석 상태의 사유. {@code LATE_ARRIVED} 는 LATE, {@code ABSENT} 는 ABSENT.
   *
   * @throws IllegalStateException 부과 대상이 아닌 상태 (호출하는 쪽이 확정 행만 넘겨야 한다)
   */
  public static ChargeReason of(AttendanceStatus status) {
    return switch (status) {
      case LATE_ARRIVED -> LATE;
      case ABSENT -> ABSENT;
      default -> throw new IllegalStateException("지각/결석 벌금 부과 대상이 아닌 참석 상태입니다: " + status);
    };
  }
}
