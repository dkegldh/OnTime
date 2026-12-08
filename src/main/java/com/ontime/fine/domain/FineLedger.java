package com.ontime.fine.domain;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.user.domain.User;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * 벌금 원장 한 행. <b>append-only</b> 다: 한 번 저장한 행은 바꾸거나 지우지 않는다.
 *
 * <ul>
 *   <li>상태 변경 메서드가 없고, 모든 컬럼이 {@code updatable = false} 이며, {@code @Immutable} 이라 필드를 바꿔도 dirty
 *       checking UPDATE가 나가지 않는다.
 *   <li>면제는 이 행을 고치지 않고 {@code type = WAIVE}, {@code ref_ledger_id = 이 행} 인 행을 추가한다. CHARGE 당 면제는
 *       하나이고 부분 유니크 인덱스 {@value #UNIQUE_WAIVE_PER_CHARGE} 가 막는다.
 *   <li>납부는 특정 CHARGE 에 묶지 않고 사용자 잔액에서 빼는 {@code type = PAYMENT} 행이다. (실제 결제가 아니라 방장의 기록)
 *   <li>잔액은 저장하지 않고 계산한다: {@code CHARGE 합 − WAIVE 합 − PAYMENT 합}
 *   <li>참석 행당 지각/결석 CHARGE는 하나다. 애플리케이션 검사와 별도로 부분 유니크 인덱스 {@value
 *       #UNIQUE_CHARGE_PER_ATTENDANCE} 가 막는다. 이 인덱스는 {@code db/migration/V1__init_schema.sql} 에서 만든다. (JPA {@code
 *       @Index(unique = true)} 는 UNIQUE 제약으로 만들어져 {@code WHERE} 를 붙일 수 없다)
 *   <li>{@code created_at} 은 auditing 대신 부과를 판정한 서버 시각을 그대로 넣는다. ({@code updated_at} 은 없음)
 * </ul>
 */
@Getter
@Entity
@Immutable
@Table(
    name = "fine_ledger",
    check = {
      @CheckConstraint(name = "chk_fine_ledger_amount", constraint = "amount >= 0"),
      // CHARGE 는 사유, 회차, 참석 행이 모두 있어야 하고, CHARGE 가 아니면 사유가 없다.
      @CheckConstraint(
          name = "chk_fine_ledger_charge",
          constraint =
              "(type = 'CHARGE' and reason is not null and meeting_id is not null"
                  + " and attendance_id is not null)"
                  + " or (type <> 'CHARGE' and reason is null)"),
      // WAIVE 는 면제하는 CHARGE 를 가리키고, WAIVE 가 아니면 가리키지 않는다.
      @CheckConstraint(
          name = "chk_fine_ledger_ref",
          constraint =
              "(type = 'WAIVE' and ref_ledger_id is not null)"
                  + " or (type <> 'WAIVE' and ref_ledger_id is null)"),
      // 납부는 1원 이상이다.
      @CheckConstraint(
          name = "chk_fine_ledger_payment_amount",
          constraint = "type <> 'PAYMENT' or amount > 0")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FineLedger {

  /** 참석 행당 CHARGE 1행을 보장하는 부분 유니크 인덱스 이름. ({@code db/migration/V1__init_schema.sql}) */
  public static final String UNIQUE_CHARGE_PER_ATTENDANCE = "uk_fine_ledger_charge_attendance";

  /** CHARGE 당 WAIVE 1행을 보장하는 부분 유니크 인덱스 이름. ({@code db/migration/V1__init_schema.sql}) */
  public static final String UNIQUE_WAIVE_PER_CHARGE = "uk_fine_ledger_waive_ref";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "group_id", nullable = false, updatable = false)
  private MeetingGroup group;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "meeting_id", updatable = false)
  private Meeting meeting;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "attendance_id", updatable = false)
  private Attendance attendance;

  /** 벌금을 내는(또는 면제·납부한) 사용자. */
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false, updatable = false)
  private User user;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false, length = 20)
  private FineLedgerType type;

  /** CHARGE 의 사유. CHARGE 가 아니면 null. */
  @Enumerated(EnumType.STRING)
  @Column(updatable = false, length = 20)
  private ChargeReason reason;

  /** 원 단위 금액(0 이상). 벌칙(TEXT) 그룹은 0. */
  @Column(nullable = false, updatable = false)
  private long amount;

  /** WAIVE 가 면제하는 CHARGE 행. WAIVE 가 아니면 null. */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "ref_ledger_id", updatable = false)
  private FineLedger refLedger;

  @Column(nullable = false, updatable = false)
  private Instant createdAt;

  private FineLedger(
      MeetingGroup group,
      Meeting meeting,
      Attendance attendance,
      User user,
      FineLedgerType type,
      ChargeReason reason,
      long amount,
      FineLedger refLedger,
      Instant createdAt) {
    this.group = group;
    this.meeting = meeting;
    this.attendance = attendance;
    this.user = user;
    this.type = type;
    this.reason = reason;
    this.amount = amount;
    this.refLedger = refLedger;
    this.createdAt = createdAt;
  }

  /**
   * 확정된 참석 행의 지각/결석 CHARGE 를 만든다. 금액은 회차에 복사된 벌금 규칙(스냅샷)으로 계산한다.
   *
   * <ul>
   *   <li>{@code LATE_ARRIVED} → 사유 LATE, {@code fine_amount}
   *   <li>{@code ABSENT} → 사유 ABSENT, {@code fine_amount × 2}
   *   <li>벌칙(TEXT) 그룹은 금액 0 (횟수만 센다)
   * </ul>
   *
   * @param now 부과를 판정한 서버 시각. {@code created_at} 이 된다.
   * @throws IllegalStateException 확정된 상태(LATE_ARRIVED, ABSENT)가 아님
   */
  public static FineLedger charge(Attendance attendance, Instant now) {
    ChargeReason reason = ChargeReason.of(attendance.getStatus());
    Meeting meeting = attendance.getMeeting();
    return new FineLedger(
        meeting.getGroup(),
        meeting,
        attendance,
        attendance.getUser(),
        FineLedgerType.CHARGE,
        reason,
        chargeAmount(meeting.getFineRule(), reason),
        null,
        now);
  }

  /**
   * CHARGE 를 전액 면제하는 WAIVE 행을 만든다. 원래 행은 바꾸지 않는다. 그룹, 회차, 참석 행, 사용자는 CHARGE 에서 복사하고(내역
   * 표시용), 사유는 비워 둔다. 벌칙(TEXT) 회차의 CHARGE(금액 0)도 면제할 수 있다.
   *
   * <p>대상이 CHARGE 가 아니면 {@code INVALID_STATE}. 이미 면제됐는지와 잔액은 서비스가 검사한다.
   *
   * @param now 면제를 기록한 서버 시각
   */
  public static FineLedger waive(FineLedger charge, Instant now) {
    if (charge.type != FineLedgerType.CHARGE) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    return new FineLedger(
        charge.group,
        charge.meeting,
        charge.attendance,
        charge.user,
        FineLedgerType.WAIVE,
        null,
        charge.amount,
        charge,
        now);
  }

  /**
   * 사용자에게서 받은 돈을 기록하는 PAYMENT 행을 만든다. 특정 CHARGE 에 묶지 않는다(회차, 참석 행, 원래 행 없음). 잔액을 넘지 않는지는
   * 서비스가 검사한다.
   *
   * @param amount 원 단위, 1 이상
   * @param now 납부를 기록한 서버 시각
   * @throws IllegalArgumentException 금액이 1 미만 (요청 검증이 먼저 막는다)
   */
  public static FineLedger payment(MeetingGroup group, User user, long amount, Instant now) {
    if (amount < 1) {
      throw new IllegalArgumentException("납부 금액은 1원 이상이어야 합니다: " + amount);
    }
    return new FineLedger(group, null, null, user, FineLedgerType.PAYMENT, null, amount, null, now);
  }

  private static long chargeAmount(FineRule fineRule, ChargeReason reason) {
    if (fineRule.getFineType() == FineType.TEXT) {
      return 0L;
    }
    return fineRule.getFineAmount() * reason.multiplier();
  }
}
