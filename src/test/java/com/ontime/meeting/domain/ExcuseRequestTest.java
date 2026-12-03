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
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

class ExcuseRequestTest {

  // 약속 2026-12-04 19:00 KST = 10:00Z. 빠지기 마감은 24시간 전인 2026-12-03T10:00:00Z (손으로 계산한 상수)
  private static final Instant DEADLINE = Instant.parse("2026-12-03T10:00:00Z");
  private static final Instant BEFORE = Instant.parse("2026-12-01T03:00:00Z");
  private static final Instant JUST_BEFORE = DEADLINE.minusNanos(1_000);

  private static Attendance readyAttendance() {
    return Attendance.ready(
        Meeting.oneTimeOf(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 12, 4),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                Instant.parse("2026-11-25T03:00:00Z"))),
        User.create("멤버"));
  }

  private static ExcuseRequest pending() {
    return ExcuseRequest.request(readyAttendance(), "출장", BEFORE);
  }

  private static void assertRejected(Runnable action, ErrorCode errorCode) {
    assertThatThrownBy(action::run)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(errorCode);
  }

  private static void assertUnchangedPending(ExcuseRequest request) {
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.PENDING);
    assertThat(request.getDecidedAt()).isNull();
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  // ---- 신청 ----

  @Test
  @DisplayName("마감 1마이크로초 전에 신청하면 PENDING이고 참석 행은 READY 그대로다")
  void request_justBeforeDeadline_pendingAndAttendanceStillReady() {
    // when
    ExcuseRequest request = ExcuseRequest.request(readyAttendance(), "출장", JUST_BEFORE);

    // then
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.PENDING);
    assertThat(request.getReason()).isEqualTo("출장");
    assertThat(request.getDecidedAt()).isNull();
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @Test
  @DisplayName("마감 정각에 신청하면 EXCUSE_DEADLINE_PASSED로 거절된다")
  void request_atDeadline_rejectedWithDeadlinePassed() {
    // given
    Attendance attendance = readyAttendance();

    // when & then
    assertRejected(
        () -> ExcuseRequest.request(attendance, null, DEADLINE), ErrorCode.EXCUSE_DEADLINE_PASSED);
    assertThat(attendance.getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @ParameterizedTest
  @EnumSource(
      value = AttendanceStatus.class,
      names = {"MOVING", "ARRIVED", "LATE", "LATE_ARRIVED", "ABSENT", "EXCUSED"})
  @DisplayName("참석 행이 READY가 아니면 마감 전이어도 INVALID_STATE로 거절된다")
  void request_attendanceNotReady_rejectedWithInvalidState(AttendanceStatus status) {
    // given
    Attendance attendance = readyAttendance();
    ReflectionTestUtils.setField(attendance, "status", status);

    // when & then
    assertRejected(() -> ExcuseRequest.request(attendance, null, BEFORE), ErrorCode.INVALID_STATE);
  }

  @Test
  @DisplayName("사유는 앞뒤 공백을 지워 저장한다 (가운데 공백은 그대로)")
  void request_paddedReason_stripped() {
    // when
    ExcuseRequest request = ExcuseRequest.request(readyAttendance(), "  출장 가요  ", BEFORE);

    // then
    assertThat(request.getReason()).isEqualTo("출장 가요");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " \t "})
  @DisplayName("사유가 없거나 비었거나 공백뿐이면 null로 저장한다")
  void request_blankReason_storedAsNull(String reason) {
    // when
    ExcuseRequest request = ExcuseRequest.request(readyAttendance(), reason, BEFORE);

    // then
    assertThat(request.getReason()).isNull();
  }

  @Test
  @DisplayName("READY가 아닌 참석 행이 마감 정각에 신청하면 마감보다 상태를 먼저 보고 INVALID_STATE로 거절된다")
  void request_notReadyAtDeadline_rejectedWithInvalidStateFirst() {
    // given
    Attendance attendance = readyAttendance();
    ReflectionTestUtils.setField(attendance, "status", AttendanceStatus.MOVING);

    // when & then
    assertRejected(() -> ExcuseRequest.request(attendance, null, DEADLINE), ErrorCode.INVALID_STATE);
  }

  // ---- 승인 ----

  @Test
  @DisplayName("마감 1마이크로초 전에 승인하면 신청은 APPROVED, 참석 행은 EXCUSED가 되고 처리 시각이 기록된다")
  void approve_justBeforeDeadline_approvedAndAttendanceExcused() {
    // given
    ExcuseRequest request = pending();

    // when
    request.approve(JUST_BEFORE);

    // then
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.APPROVED);
    assertThat(request.getDecidedAt()).isEqualTo(JUST_BEFORE);
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.EXCUSED);
  }

  @Test
  @DisplayName("참석 행이 READY가 아니게 됐으면 승인은 INVALID_STATE로 거절되고 신청은 PENDING 그대로다")
  void approve_attendanceNoLongerReady_rejectedAndRequestUnchanged() {
    // given
    ExcuseRequest request = pending();
    ReflectionTestUtils.setField(request.getAttendance(), "status", AttendanceStatus.MOVING);

    // when & then
    assertRejected(() -> request.approve(BEFORE), ErrorCode.INVALID_STATE);
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.PENDING);
    assertThat(request.getDecidedAt()).isNull();
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.MOVING);
  }

  // ---- 승인·거절·취소 공통 ----

  static Stream<Arguments> decisions() {
    return Stream.of(
        Arguments.of("승인", (BiConsumer<ExcuseRequest, Instant>) ExcuseRequest::approve),
        Arguments.of("거절", (BiConsumer<ExcuseRequest, Instant>) ExcuseRequest::reject),
        Arguments.of("취소", (BiConsumer<ExcuseRequest, Instant>) ExcuseRequest::cancel));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("decisions")
  @DisplayName("마감 정각의 승인·거절·취소는 EXCUSE_DEADLINE_PASSED로 거절되고 신청과 참석 행이 바뀌지 않는다")
  void decide_atDeadline_rejectedWithDeadlinePassed(
      String name, BiConsumer<ExcuseRequest, Instant> decision) {
    // given
    ExcuseRequest request = pending();

    // when & then
    assertRejected(() -> decision.accept(request, DEADLINE), ErrorCode.EXCUSE_DEADLINE_PASSED);
    assertUnchangedPending(request);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("decisions")
  @DisplayName("이미 처리된(거절된) 신청의 승인·거절·취소는 INVALID_STATE로 거절되고 바뀌지 않는다")
  void decide_alreadyDecided_rejectedWithInvalidState(
      String name, BiConsumer<ExcuseRequest, Instant> decision) {
    // given
    ExcuseRequest request = pending();
    request.reject(BEFORE);

    // when & then
    assertRejected(() -> decision.accept(request, BEFORE.plusSeconds(60)), ErrorCode.INVALID_STATE);
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.REJECTED);
    assertThat(request.getDecidedAt()).isEqualTo(BEFORE);
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("decisions")
  @DisplayName("이미 처리된 신청을 마감 정각에 승인·거절·취소하면 마감보다 상태를 먼저 보고 INVALID_STATE로 거절된다")
  void decide_alreadyDecidedAtDeadline_rejectedWithInvalidStateFirst(
      String name, BiConsumer<ExcuseRequest, Instant> decision) {
    // given
    ExcuseRequest request = pending();
    request.reject(BEFORE);

    // when & then
    assertRejected(() -> decision.accept(request, DEADLINE), ErrorCode.INVALID_STATE);
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.REJECTED);
    assertThat(request.getDecidedAt()).isEqualTo(BEFORE);
  }

  @Test
  @DisplayName("거절하면 REJECTED가 되고 참석 행은 READY 그대로다")
  void reject_beforeDeadline_rejectedAndAttendanceStillReady() {
    // given
    ExcuseRequest request = pending();

    // when
    request.reject(JUST_BEFORE);

    // then
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.REJECTED);
    assertThat(request.getDecidedAt()).isEqualTo(JUST_BEFORE);
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @Test
  @DisplayName("취소하면 CANCELED가 되고 참석 행은 READY 그대로다")
  void cancel_beforeDeadline_canceledAndAttendanceStillReady() {
    // given
    ExcuseRequest request = pending();

    // when
    request.cancel(JUST_BEFORE);

    // then
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.CANCELED);
    assertThat(request.getDecidedAt()).isEqualTo(JUST_BEFORE);
    assertThat(request.getAttendance().getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  // ---- 응답 상태 ----

  @Test
  @DisplayName("처리되지 않은 신청은 마감 1마이크로초 전까지 PENDING, 마감 정각부터 EXPIRED로 보인다")
  void stateAt_pending_expiresExactlyAtDeadline() {
    // given
    ExcuseRequest request = pending();

    // when & then
    assertThat(request.stateAt(JUST_BEFORE)).isEqualTo(ExcuseRequestState.PENDING);
    assertThat(request.stateAt(DEADLINE)).isEqualTo(ExcuseRequestState.EXPIRED);
    assertThat(request.getStatus()).isEqualTo(ExcuseRequestStatus.PENDING);
  }

  @Test
  @DisplayName("처리된 신청은 마감이 지나도 처리된 상태 그대로 보인다")
  void stateAt_decided_keepsDecidedStateAfterDeadline() {
    // given
    ExcuseRequest approved = pending();
    approved.approve(BEFORE);
    ExcuseRequest rejected = pending();
    rejected.reject(BEFORE);
    ExcuseRequest canceled = pending();
    canceled.cancel(BEFORE);

    // when & then
    assertThat(approved.stateAt(DEADLINE)).isEqualTo(ExcuseRequestState.APPROVED);
    assertThat(rejected.stateAt(DEADLINE)).isEqualTo(ExcuseRequestState.REJECTED);
    assertThat(canceled.stateAt(DEADLINE)).isEqualTo(ExcuseRequestState.CANCELED);
  }
}
