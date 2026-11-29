package com.ontime.fine.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.user.domain.User;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

class FineLedgerTest {

  // 약속 2026-12-04 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분. (기대값은 손으로 계산한 상수)
  private static final Instant LATE_FROM = Instant.parse("2026-12-04T10:05:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");
  private static final Instant CHARGED_AT = Instant.parse("2026-12-04T11:00:00.123456Z");
  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  private static MeetingGroup group(FineRule fineRule) {
    return MeetingGroup.createOneTime(
        "금요일 모임",
        Place.of("강남역", LAT, LNG),
        LocalDate.of(2026, 12, 4),
        LocalTime.of(19, 0),
        ArrivalRule.of(5, 60, 200),
        fineRule,
        Instant.parse("2026-11-25T03:00:00Z"));
  }

  private static Attendance lateArrived(Meeting meeting) {
    Attendance attendance = Attendance.ready(meeting, User.create("멤버"));
    attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);
    return attendance;
  }

  private static Attendance absent(Meeting meeting) {
    Attendance attendance = Attendance.ready(meeting, User.create("멤버"));
    attendance.applyDeadlines(ABSENT_FROM);
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    return attendance;
  }

  @Test
  @DisplayName("지각 도착(LATE_ARRIVED)은 사유 LATE, 지각비 1배(3,000원) CHARGE가 된다")
  void charge_lateArrived_lateReasonSingleAmount() {
    // given
    Attendance attendance = lateArrived(Meeting.oneTimeOf(group(FineRule.money(3000))));

    // when
    FineLedger ledger = FineLedger.charge(attendance, CHARGED_AT);

    // then
    assertThat(ledger.getType()).isEqualTo(FineLedgerType.CHARGE);
    assertThat(ledger.getReason()).isEqualTo(ChargeReason.LATE);
    assertThat(ledger.getAmount()).isEqualTo(3000L);
  }

  @Test
  @DisplayName("결석(ABSENT)은 사유 ABSENT, 지각비 2배(6,000원) CHARGE가 된다")
  void charge_absent_absentReasonDoubleAmount() {
    // given
    Attendance attendance = absent(Meeting.oneTimeOf(group(FineRule.money(3000))));

    // when
    FineLedger ledger = FineLedger.charge(attendance, CHARGED_AT);

    // then
    assertThat(ledger.getType()).isEqualTo(FineLedgerType.CHARGE);
    assertThat(ledger.getReason()).isEqualTo(ChargeReason.ABSENT);
    assertThat(ledger.getAmount()).isEqualTo(6000L);
  }

  @Test
  @DisplayName("지각비 최대값(1,000,000원)의 결석은 2,000,000원이다")
  void charge_absentWithMaxFine_doubled() {
    // given
    Attendance attendance = absent(Meeting.oneTimeOf(group(FineRule.money(1_000_000))));

    // when & then
    assertThat(FineLedger.charge(attendance, CHARGED_AT).getAmount()).isEqualTo(2_000_000L);
  }

  @Test
  @DisplayName("벌칙(TEXT) 그룹의 지각 도착은 금액 0, 사유 LATE로 기록된다")
  void charge_textGroupLateArrived_zeroAmount() {
    // given
    Attendance attendance = lateArrived(Meeting.oneTimeOf(group(FineRule.text("커피 사기"))));

    // when
    FineLedger ledger = FineLedger.charge(attendance, CHARGED_AT);

    // then
    assertThat(ledger.getReason()).isEqualTo(ChargeReason.LATE);
    assertThat(ledger.getAmount()).isZero();
  }

  @Test
  @DisplayName("벌칙(TEXT) 그룹의 결석은 금액 0, 사유 ABSENT로 기록된다 (요약에서 벌칙 2회로 환산)")
  void charge_textGroupAbsent_zeroAmount() {
    // given
    Attendance attendance = absent(Meeting.oneTimeOf(group(FineRule.text("커피 사기"))));

    // when
    FineLedger ledger = FineLedger.charge(attendance, CHARGED_AT);

    // then
    assertThat(ledger.getReason()).isEqualTo(ChargeReason.ABSENT);
    assertThat(ledger.getAmount()).isZero();
  }

  @Test
  @DisplayName("금액은 그룹이 아니라 회차에 복사된 벌금 규칙(스냅샷)으로 계산한다")
  void charge_usesMeetingSnapshotNotGroupRule() {
    // given: 회차를 만든 뒤 그룹의 지각비가 바뀐 상황
    MeetingGroup group = group(FineRule.money(3000));
    Meeting meeting = Meeting.oneTimeOf(group);
    ReflectionTestUtils.setField(group, "fineRule", FineRule.money(9999));
    Attendance attendance = absent(meeting);

    // when & then
    assertThat(FineLedger.charge(attendance, CHARGED_AT).getAmount()).isEqualTo(6000L);
  }

  @Test
  @DisplayName("CHARGE는 참석 행의 그룹, 회차, 참석 행, 사용자를 가리키고 생성 시각은 넘겨받은 서버 시각이다")
  void charge_referencesAttendanceAndUsesServerTime() {
    // given
    MeetingGroup group = group(FineRule.money(3000));
    Meeting meeting = Meeting.oneTimeOf(group);
    Attendance attendance = absent(meeting);

    // when
    FineLedger ledger = FineLedger.charge(attendance, CHARGED_AT);

    // then
    assertThat(ledger.getGroup()).isSameAs(group);
    assertThat(ledger.getMeeting()).isSameAs(meeting);
    assertThat(ledger.getAttendance()).isSameAs(attendance);
    assertThat(ledger.getUser()).isSameAs(attendance.getUser());
    assertThat(ledger.getRefLedger()).isNull();
    assertThat(ledger.getCreatedAt()).isEqualTo(CHARGED_AT);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING", "ARRIVED", "EXCUSED"})
  @DisplayName("결과가 확정되지 않았거나 벌금 대상이 아닌 상태는 CHARGE를 만들 수 없다 (LATE는 아래 테스트)")
  void charge_notConfirmedLate_rejected(AttendanceStatus status) {
    // given
    Attendance attendance =
        Attendance.ready(Meeting.oneTimeOf(group(FineRule.money(3000))), User.create("멤버"));
    ReflectionTestUtils.setField(attendance, "status", status);

    // when & then
    assertThatThrownBy(() -> FineLedger.charge(attendance, CHARGED_AT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(status.name());
  }

  @Test
  @DisplayName("LATE(아직 도착 전)인 동안은 부과하지 않는다")
  void charge_lateNotYetArrived_rejected() {
    // given: 스케줄러가 지각으로 바꾼 행
    Attendance attendance =
        Attendance.ready(Meeting.oneTimeOf(group(FineRule.money(3000))), User.create("멤버"));
    attendance.markLate(LATE_FROM);

    // when & then
    assertThatThrownBy(() -> FineLedger.charge(attendance, CHARGED_AT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("LATE");
  }
}
