package com.ontime.meeting.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.user.domain.User;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

/** 지각/결석 스케줄러가 쓰는 참석 전이: markLate, markAbsent, applyDeadlines. */
class AttendanceDeadlineTest {

  // 약속 2026-12-04 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분.
  // 10:05:00Z 정각부터 지각, 11:00:00Z 정각부터 결석이다. (기대값은 손으로 계산한 상수)
  private static final Instant LATE_FROM = Instant.parse("2026-12-04T10:05:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");

  // 미리 넣는 출발/도착 시각. 전이 시각과 무관한 고정값이다. (스케줄러 전이가 이 값을 바꾸지 않는지 본다)
  private static final Instant DEPARTED_AT = Instant.parse("2026-12-04T09:30:00Z");
  private static final Instant ARRIVED_ON_TIME_AT = Instant.parse("2026-12-04T09:58:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");

  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  private static Attendance attendanceIn(AttendanceStatus status) {
    Meeting meeting =
        Meeting.oneTimeOf(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", LAT, LNG),
                LocalDate.of(2026, 12, 4),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                Instant.parse("2026-11-25T03:00:00Z")));
    Attendance attendance = Attendance.ready(meeting, User.create("멤버"));
    switch (status) {
      case READY -> {}
      case MOVING -> attendance.depart(DEPARTED_AT);
      case ARRIVED -> attendance.arrive(ARRIVED_ON_TIME_AT, LAT, LNG);
      case LATE -> attendance.markLate(LATE_FROM);
      case LATE_ARRIVED -> attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
      case ABSENT -> {
        attendance.markLate(LATE_FROM);
        attendance.markAbsent(ABSENT_FROM);
      }
      case EXCUSED ->
          // 빠지기(Phase 5)는 아직 전이 메서드가 없어 상태만 넣는다.
          ReflectionTestUtils.setField(
              attendance, "status", AttendanceStatus.EXCUSED);
    }
    assertThat(attendance.getStatus()).isEqualTo(status);
    return attendance;
  }

  // ---- markLate ----

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING"})
  @DisplayName("유예 끝 정각에 READY/MOVING을 지각 처리하면 LATE가 되고 출발/도착 시각은 그대로다")
  void markLate_atGraceDeadline_becomesLate(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);
    Instant departedAt = attendance.getDepartedAt();

    // when
    attendance.markLate(LATE_FROM);

    // then
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.LATE);
    assertThat(attendance.getDepartedAt()).isEqualTo(departedAt);
    assertThat(attendance.getArrivedAt()).isNull();
  }

  @Test
  @DisplayName("MOVING을 지각 처리해도 출발 시각은 남는다")
  void markLate_moving_keepsDepartedAt() {
    // given
    Attendance attendance = attendanceIn(AttendanceStatus.MOVING);

    // when
    attendance.markLate(LATE_FROM);

    // then
    assertThat(attendance.getDepartedAt()).isEqualTo(DEPARTED_AT);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING"})
  @DisplayName("유예 끝 1나노초 전에 지각 처리하면 INVALID_STATE로 거절되고 상태는 그대로다")
  void markLate_beforeGraceDeadline_rejectedWithInvalidState(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);

    // when & then
    assertThatThrownBy(() -> attendance.markLate(LATE_FROM.minusNanos(1)))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(attendance.getStatus()).isEqualTo(from);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"ARRIVED", "LATE", "LATE_ARRIVED", "ABSENT", "EXCUSED"})
  @DisplayName("READY/MOVING이 아니면 지각 처리가 INVALID_STATE로 거절되고 상태는 그대로다")
  void markLate_notReadyOrMoving_rejectedWithInvalidState(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);

    // when & then
    assertThatThrownBy(() -> attendance.markLate(ABSENT_FROM))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(attendance.getStatus()).isEqualTo(from);
  }

  // ---- markAbsent ----

  @Test
  @DisplayName("결석 시각 정각에 LATE를 결석 처리하면 ABSENT가 되고 도착 시각은 없다")
  void markAbsent_atAbsentDeadline_becomesAbsent() {
    // given
    Attendance attendance = attendanceIn(AttendanceStatus.LATE);

    // when
    attendance.markAbsent(ABSENT_FROM);

    // then
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(attendance.getArrivedAt()).isNull();
  }

  @Test
  @DisplayName("결석 시각 1나노초 전에 결석 처리하면 INVALID_STATE로 거절되고 LATE 그대로다")
  void markAbsent_beforeAbsentDeadline_rejectedWithInvalidState() {
    // given
    Attendance attendance = attendanceIn(AttendanceStatus.LATE);

    // when & then
    assertThatThrownBy(() -> attendance.markAbsent(ABSENT_FROM.minusNanos(1)))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.LATE);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING", "ARRIVED", "LATE_ARRIVED", "ABSENT", "EXCUSED"})
  @DisplayName("LATE가 아니면 결석 처리가 INVALID_STATE로 거절되고 상태는 그대로다 (READY/MOVING도 LATE를 거쳐야 한다)")
  void markAbsent_notLate_rejectedWithInvalidState(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);

    // when & then
    assertThatThrownBy(() -> attendance.markAbsent(ABSENT_FROM))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(attendance.getStatus()).isEqualTo(from);
  }

  // ---- applyDeadlines ----

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING", "LATE"})
  @DisplayName("결석 시각 정각에 스케줄러가 돌면 READY/MOVING/LATE가 한 번에 ABSENT가 된다")
  void applyDeadlines_atAbsentDeadline_pendingBecomesAbsent(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);

    // when
    attendance.applyDeadlines(ABSENT_FROM);

    // then
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.ABSENT);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING"})
  @DisplayName("유예 끝 정각에 스케줄러가 돌면 READY/MOVING은 LATE가 되고 결석까지는 가지 않는다")
  void applyDeadlines_atGraceDeadline_becomesLate(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);

    // when
    attendance.applyDeadlines(LATE_FROM);

    // then
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.LATE);
  }

  @Test
  @DisplayName("결석 시각 1나노초 전에 스케줄러가 돌면 READY는 LATE까지만 간다")
  void applyDeadlines_justBeforeAbsentDeadline_readyBecomesLateOnly() {
    // given
    Attendance attendance = attendanceIn(AttendanceStatus.READY);

    // when
    attendance.applyDeadlines(ABSENT_FROM.minusNanos(1));

    // then
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.LATE);
  }

  @Test
  @DisplayName("결석 시각 1나노초 전에 스케줄러가 돌면 LATE는 그대로다")
  void applyDeadlines_justBeforeAbsentDeadline_lateUnchanged() {
    // given
    Attendance attendance = attendanceIn(AttendanceStatus.LATE);

    // when
    attendance.applyDeadlines(ABSENT_FROM.minusNanos(1));

    // then
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.LATE);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"READY", "MOVING"})
  @DisplayName("유예 끝 1나노초 전에 스케줄러가 돌면 READY/MOVING은 그대로다")
  void applyDeadlines_beforeGraceDeadline_unchanged(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);

    // when
    attendance.applyDeadlines(LATE_FROM.minusNanos(1));

    // then
    assertThat(attendance.getStatus()).isEqualTo(from);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"ARRIVED", "LATE_ARRIVED", "ABSENT", "EXCUSED"})
  @DisplayName("이미 끝난 상태는 결석 시각이 지나도 스케줄러가 바꾸지 않고 도착 시각도 그대로다")
  void applyDeadlines_finalStatus_unchanged(AttendanceStatus from) {
    // given
    Attendance attendance = attendanceIn(from);
    Instant arrivedAt = attendance.getArrivedAt();

    // when
    attendance.applyDeadlines(ABSENT_FROM.plusSeconds(3600));

    // then
    assertThat(attendance.getStatus()).isEqualTo(from);
    assertThat(attendance.getArrivedAt()).isEqualTo(arrivedAt);
  }
}
