package com.ontime.meeting.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MeetingTest {

  private static final Instant NOW = Instant.parse("2026-11-25T03:00:00Z");

  // 2026-12-04 19:00 KST = 2026-12-04T10:00:00Z
  private static final Instant MEETING_AT = Instant.parse("2026-12-04T10:00:00Z");

  private static MeetingGroup group(FineRule fineRule) {
    return MeetingGroup.createOneTime(
        "금요일 모임",
        Place.of("강남역 11번 출구", 37.4979, 127.0276),
        LocalDate.of(2026, 12, 4),
        LocalTime.of(19, 0),
        ArrivalRule.of(5, 60, 200),
        fineRule,
        NOW);
  }

  @Test
  @DisplayName("일회성 회차는 KST 약속 일시를 UTC로 바꿔 저장하고 SCHEDULED로 시작한다")
  void oneTimeOf_convertsKstMeetingTimeAndStartsScheduled() {
    // when
    Meeting meeting = Meeting.oneTimeOf(group(FineRule.money(3000)));

    // then
    assertThat(meeting.getMeetingAt()).isEqualTo(MEETING_AT);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("회차는 그룹의 장소, 지각 규칙, 벌금 규칙 값을 복사하고 같은 인스턴스를 공유하지 않는다")
  void oneTimeOf_copiesGroupRulesAsSeparateInstances() {
    // given
    MeetingGroup group = group(FineRule.money(3000));

    // when
    Meeting meeting = Meeting.oneTimeOf(group);

    // then
    assertThat(meeting.getPlace().getName()).isEqualTo("강남역 11번 출구");
    assertThat(meeting.getPlace().getLatitude()).isEqualTo(37.4979);
    assertThat(meeting.getPlace().getLongitude()).isEqualTo(127.0276);
    assertThat(meeting.getArrivalRule().getGraceMinutes()).isEqualTo(5);
    assertThat(meeting.getArrivalRule().getAbsentAfterMinutes()).isEqualTo(60);
    assertThat(meeting.getArrivalRule().getArrivalRadiusM()).isEqualTo(200);
    assertThat(meeting.getFineRule().getFineType()).isEqualTo(FineType.MONEY);
    assertThat(meeting.getFineRule().getFineAmount()).isEqualTo(3000L);
    assertThat(meeting.getPlace()).isNotSameAs(group.getPlace());
    assertThat(meeting.getArrivalRule()).isNotSameAs(group.getArrivalRule());
    assertThat(meeting.getFineRule()).isNotSameAs(group.getFineRule());
  }

  @Test
  @DisplayName("벌칙(TEXT) 그룹의 회차는 벌칙 문구와 금액 0을 복사한다")
  void oneTimeOf_textFine_copiesPenaltyTextAndZeroAmount() {
    // when
    Meeting meeting = Meeting.oneTimeOf(group(FineRule.text("커피 사기")));

    // then
    assertThat(meeting.getFineRule().getFineType()).isEqualTo(FineType.TEXT);
    assertThat(meeting.getFineRule().getFineAmount()).isZero();
    assertThat(meeting.getFineRule().getPenaltyText()).isEqualTo("커피 사기");
  }

  @Test
  @DisplayName("일회성 그룹에는 정기 회차를 만들 수 없다")
  void recurringOf_oneTimeGroup_rejected() {
    assertThatThrownBy(() -> Meeting.recurringOf(group(FineRule.money(3000)), MEETING_AT))
        .isInstanceOf(IllegalStateException.class);
  }

  // ---- 회차 상태 전이 (지각/결석 스케줄러) ----
  // 약속 10:00:00Z, 결석 판정 60분 → 결석 시각 11:00:00Z. (기대값은 손으로 계산한 상수)

  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");

  private static Meeting scheduledMeeting() {
    return Meeting.oneTimeOf(group(FineRule.money(3000)));
  }

  private static Meeting ongoingMeeting() {
    Meeting meeting = scheduledMeeting();
    meeting.start(MEETING_AT);
    return meeting;
  }

  @Test
  @DisplayName("약속 시각 정각에는 회차가 시작한 것으로 본다")
  void hasStartedAt_atMeetingAt_true() {
    // when & then
    assertThat(scheduledMeeting().hasStartedAt(MEETING_AT)).isTrue();
  }

  @Test
  @DisplayName("약속 시각 1나노초 전에는 회차가 아직 시작하지 않았다")
  void hasStartedAt_justBeforeMeetingAt_false() {
    // when & then
    assertThat(scheduledMeeting().hasStartedAt(MEETING_AT.minusNanos(1))).isFalse();
  }

  @Test
  @DisplayName("약속 시각 정각에 SCHEDULED 회차를 시작하면 ONGOING이 된다")
  void start_atMeetingAt_becomesOngoing() {
    // given
    Meeting meeting = scheduledMeeting();

    // when
    meeting.start(MEETING_AT);

    // then
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.ONGOING);
  }

  @Test
  @DisplayName("약속 시각 1나노초 전에 시작하면 INVALID_STATE로 거절되고 SCHEDULED 그대로다")
  void start_beforeMeetingAt_rejectedWithInvalidState() {
    // given
    Meeting meeting = scheduledMeeting();

    // when & then
    assertThatThrownBy(() -> meeting.start(MEETING_AT.minusNanos(1)))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("이미 ONGOING인 회차를 다시 시작하면 INVALID_STATE로 거절되고 ONGOING 그대로다")
  void start_ongoing_rejectedWithInvalidState() {
    // given
    Meeting meeting = ongoingMeeting();

    // when & then
    assertThatThrownBy(() -> meeting.start(MEETING_AT.plusSeconds(60)))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.ONGOING);
  }

  @Test
  @DisplayName("CLOSED 회차를 시작하면 INVALID_STATE로 거절되고 CLOSED 그대로다")
  void start_closed_rejectedWithInvalidState() {
    // given
    Meeting meeting = ongoingMeeting();
    meeting.close(ABSENT_FROM);

    // when & then
    assertThatThrownBy(() -> meeting.start(ABSENT_FROM))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.CLOSED);
  }

  @Test
  @DisplayName("결석 시각 정각에 ONGOING 회차를 닫으면 CLOSED가 된다")
  void close_atAbsentDeadline_becomesClosed() {
    // given
    Meeting meeting = ongoingMeeting();

    // when
    meeting.close(ABSENT_FROM);

    // then
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.CLOSED);
  }

  @Test
  @DisplayName("결석 시각 1나노초 전에 닫으면 INVALID_STATE로 거절되고 ONGOING 그대로다")
  void close_beforeAbsentDeadline_rejectedWithInvalidState() {
    // given
    Meeting meeting = ongoingMeeting();

    // when & then
    assertThatThrownBy(() -> meeting.close(ABSENT_FROM.minusNanos(1)))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.ONGOING);
  }

  @Test
  @DisplayName("SCHEDULED 회차는 결석 시각이 지나도 바로 닫을 수 없다 (INVALID_STATE, 시작을 먼저 거친다)")
  void close_scheduled_rejectedWithInvalidState() {
    // given
    Meeting meeting = scheduledMeeting();

    // when & then
    assertThatThrownBy(() -> meeting.close(ABSENT_FROM))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("이미 CLOSED인 회차를 다시 닫으면 INVALID_STATE로 거절된다")
  void close_closed_rejectedWithInvalidState() {
    // given
    Meeting meeting = ongoingMeeting();
    meeting.close(ABSENT_FROM);

    // when & then
    assertThatThrownBy(() -> meeting.close(ABSENT_FROM.plusSeconds(60)))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.INVALID_STATE);
    assertThat(meeting.getStatus()).isEqualTo(MeetingStatus.CLOSED);
  }

  // ---- 빠지기 마감 ----

  // 약속 2026-12-04T10:00:00Z 의 빠지기 마감은 24시간 전인 2026-12-03T10:00:00Z (손으로 계산한 상수)
  private static final Instant EXCUSE_DEADLINE = Instant.parse("2026-12-03T10:00:00Z");

  @Test
  @DisplayName("빠지기 마감은 약속 24시간 전이다")
  void excuseDeadline_is24HoursBeforeMeeting() {
    // when
    Instant deadline = Meeting.oneTimeOf(group(FineRule.money(3000))).excuseDeadline();

    // then
    assertThat(deadline).isEqualTo(EXCUSE_DEADLINE);
  }

  @Test
  @DisplayName("빠지기 마감 1마이크로초 전에는 마감 전이고, 마감 정각부터 마감이 지난 것이다")
  void isExcuseClosedAt_closesExactlyAtDeadline() {
    // given
    Meeting meeting = Meeting.oneTimeOf(group(FineRule.money(3000)));

    // when & then
    assertThat(meeting.isExcuseClosedAt(EXCUSE_DEADLINE.minusNanos(1_000))).isFalse();
    assertThat(meeting.isExcuseClosedAt(EXCUSE_DEADLINE)).isTrue();
    assertThat(meeting.isExcuseClosedAt(EXCUSE_DEADLINE.plusNanos(1_000))).isTrue();
  }

  @Test
  @DisplayName("쿼리용 마감 상한(meeting_at <= now + 24h)은 엔티티 판정과 같은 경계다: 마감 정각엔 포함, 1마이크로초 전엔 제외")
  void excuseClosedMeetingAtOrBefore_matchesIsExcuseClosedAt() {
    // given: 마감 정각과 그 1마이크로초 전의 서버 시각
    Instant atDeadline = EXCUSE_DEADLINE;
    Instant justBefore = EXCUSE_DEADLINE.minusNanos(1_000);

    // when & then: 상한이 약속 시각과 같으면(meeting_at <= 상한) 마감이 지난 것으로 걸린다
    assertThat(Meeting.excuseClosedMeetingAtOrBefore(atDeadline)).isEqualTo(MEETING_AT);
    assertThat(Meeting.excuseClosedMeetingAtOrBefore(justBefore)).isBefore(MEETING_AT);
  }
}
