package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.InviteCodeRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

/**
 * 지각/결석 스케줄러의 회차 처리를 실제 DB로 검증한다. 테스트 설정은 매분 도는 스케줄러를 끄므로, 스케줄러 객체를 직접 만들어
 * {@link AttendanceDeadlineScheduler#runAt} 을 호출한다. (회차마다 실제 트랜잭션이 커밋된다)
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class AttendanceDeadlineServiceTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분. (기대값은 손으로 계산한 상수)
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 31);
  private static final Instant MEETING_AT = Instant.parse("2026-12-31T10:00:00Z");
  private static final Instant LATE_FROM = Instant.parse("2026-12-31T10:05:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");

  // 미리 넣는 출발/도착 시각. 전이 시각과 무관한 고정값이다.
  private static final Instant DEPARTED_AT = Instant.parse("2026-12-31T09:30:00Z");
  private static final Instant ARRIVED_ON_TIME_AT = Instant.parse("2026-12-31T09:58:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-31T10:10:00Z");

  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private InviteCodeRepository inviteCodeRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private MutableClock mutableClock;
  @Autowired private Clock clock;
  @Autowired private ApplicationContext context;

  private AttendanceDeadlineScheduler scheduler;

  @BeforeEach
  void setUp() {
    mutableClock.setInstant(MutableClockConfig.NOW);
    scheduler = new AttendanceDeadlineScheduler(attendanceDeadlineService, clock);
  }

  @AfterEach
  void tearDown() {
    attendanceRepository.deleteAllInBatch();
    meetingRepository.deleteAllInBatch();
    inviteCodeRepository.deleteAllInBatch();
    groupMemberRepository.deleteAllInBatch();
    meetingGroupRepository.deleteAllInBatch();
    userRepository.deleteAllInBatch();
  }

  // ---- 준비 ----

  private MeetingGroup saveGroup(LocalDate date, LocalTime time) {
    return meetingGroupRepository.save(
        MeetingGroup.createOneTime(
            "금요일 모임",
            Place.of("강남역", LAT, LNG),
            date,
            time,
            ArrivalRule.of(5, 60, 200),
            FineRule.money(3000),
            MutableClockConfig.NOW));
  }

  private Meeting saveMeeting(LocalDate date, LocalTime time) {
    return meetingRepository.save(Meeting.oneTimeOf(saveGroup(date, time)));
  }

  /** 2026-12-31 19:00 KST 회차. */
  private Meeting saveMeeting() {
    return saveMeeting(MEETING_DATE, LocalTime.of(19, 0));
  }

  /** 회차에 {@code status} 인 참석 행을 만든다. 상태는 엔티티의 전이 메서드로 만든다. */
  private Attendance saveAttendance(Meeting meeting, AttendanceStatus status) {
    User user = userRepository.save(User.create("멤버-" + status));
    groupMemberRepository.save(GroupMember.member(meeting.getGroup(), user));
    Attendance attendance = Attendance.ready(meeting, user);
    switch (status) {
      case READY -> {}
      case MOVING -> attendance.depart(DEPARTED_AT);
      case ARRIVED -> attendance.arrive(ARRIVED_ON_TIME_AT, LAT, LNG);
      case LATE -> attendance.markLate(LATE_FROM);
      case LATE_ARRIVED -> attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
      default -> throw new IllegalArgumentException(status.name());
    }
    return attendanceRepository.save(attendance);
  }

  private Attendance reload(Attendance attendance) {
    return attendanceRepository.findById(attendance.getId()).orElseThrow();
  }

  private MeetingStatus statusOf(Meeting meeting) {
    return meetingRepository.findById(meeting.getId()).orElseThrow().getStatus();
  }

  // ---- 처리 대상 회차 ----

  @Test
  @DisplayName("약속 시각 정각인 회차는 처리 대상이고, 1초 뒤에 열리는 회차는 아니다")
  void findMeetingIdsToProcess_includesFromMeetingAt() {
    // given
    Meeting startsNow = saveMeeting(MEETING_DATE, LocalTime.of(19, 0));
    saveMeeting(MEETING_DATE, LocalTime.of(19, 0, 1));

    // when & then
    assertThat(attendanceDeadlineService.findMeetingIdsToProcess(MEETING_AT))
        .containsExactly(startsNow.getId());
  }

  @Test
  @DisplayName("SCHEDULED, ONGOING 회차는 처리 대상이고, CLOSED 회차와 삭제된 그룹의 회차는 아니다")
  void findMeetingIdsToProcess_excludesClosedAndDeletedGroup() {
    // given
    Meeting scheduled = saveMeeting();
    Meeting ongoing = Meeting.oneTimeOf(saveGroup(MEETING_DATE, LocalTime.of(19, 0)));
    ongoing.start(MEETING_AT);
    meetingRepository.save(ongoing);
    Meeting closed = Meeting.oneTimeOf(saveGroup(MEETING_DATE, LocalTime.of(19, 0)));
    closed.start(MEETING_AT);
    closed.close(ABSENT_FROM);
    meetingRepository.save(closed);
    MeetingGroup deletedGroup = saveGroup(MEETING_DATE, LocalTime.of(19, 0));
    meetingRepository.save(Meeting.oneTimeOf(deletedGroup));
    deletedGroup.delete(MutableClockConfig.NOW);
    meetingGroupRepository.save(deletedGroup);

    // when & then
    assertThat(attendanceDeadlineService.findMeetingIdsToProcess(ABSENT_FROM))
        .containsExactly(scheduled.getId(), ongoing.getId());
  }

  // ---- 회차 처리 ----

  @Test
  @DisplayName("약속 시각 정각(유예 전)에 돌면 회차는 ONGOING이 되고 READY/MOVING은 그대로다")
  void runAt_meetingAt_startsMeetingOnly() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    Attendance moving = saveAttendance(meeting, AttendanceStatus.MOVING);

    // when
    int failed = scheduler.runAt(MEETING_AT);

    // then
    assertThat(failed).isZero();
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.READY);
    assertThat(reload(ready).getVersion()).isZero();
    assertThat(reload(moving).getStatus()).isEqualTo(AttendanceStatus.MOVING);
    assertThat(reload(moving).getVersion()).isZero();
  }

  @Test
  @DisplayName("약속 시각 1초 전에는 회차가 SCHEDULED 그대로다")
  void runAt_beforeMeetingAt_meetingUnchanged() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);

    // when
    scheduler.runAt(MEETING_AT.minusSeconds(1));

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @Test
  @DisplayName("유예 끝 정각에 돌면 READY/MOVING은 LATE가 되고, 출발 시각은 남고, 도착한 행은 바뀌지 않는다")
  void runAt_graceDeadline_marksLate() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    Attendance moving = saveAttendance(meeting, AttendanceStatus.MOVING);
    Attendance arrived = saveAttendance(meeting, AttendanceStatus.ARRIVED);

    // when
    int failed = scheduler.runAt(LATE_FROM);

    // then
    assertThat(failed).isZero();
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.LATE);
    assertThat(reload(moving).getStatus()).isEqualTo(AttendanceStatus.LATE);
    assertThat(reload(moving).getDepartedAt()).isEqualTo(DEPARTED_AT);
    assertThat(reload(arrived).getStatus()).isEqualTo(AttendanceStatus.ARRIVED);
    assertThat(reload(arrived).getVersion()).isZero();
  }

  @Test
  @DisplayName("유예 끝 1초 전에 돌면 READY는 그대로다")
  void runAt_beforeGraceDeadline_readyUnchanged() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);

    // when
    scheduler.runAt(LATE_FROM.minusSeconds(1));

    // then
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.READY);
    assertThat(reload(ready).getVersion()).isZero();
  }

  @Test
  @DisplayName("결석 시각 1초 전에 돌면 LATE는 그대로고 회차는 닫히지 않는다")
  void runAt_beforeAbsentDeadline_lateUnchangedAndMeetingOpen() {
    // given
    Meeting meeting = saveMeeting();
    Attendance late = saveAttendance(meeting, AttendanceStatus.LATE);

    // when
    scheduler.runAt(ABSENT_FROM.minusSeconds(1));

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    assertThat(reload(late).getStatus()).isEqualTo(AttendanceStatus.LATE);
    assertThat(reload(late).getVersion()).isZero();
  }

  @Test
  @DisplayName("결석 시각 정각에 처음 돌아도(앞선 실행이 없었음) READY/MOVING/LATE는 ABSENT, 회차는 CLOSED가 되고 도착한 행은 그대로다")
  void runAt_absentDeadlineFromScheduled_closesMeeting() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    Attendance moving = saveAttendance(meeting, AttendanceStatus.MOVING);
    Attendance late = saveAttendance(meeting, AttendanceStatus.LATE);
    Attendance arrived = saveAttendance(meeting, AttendanceStatus.ARRIVED);
    Attendance lateArrived = saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);

    // when
    int failed = scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(failed).isZero();
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(reload(moving).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(reload(moving).getDepartedAt()).isEqualTo(DEPARTED_AT);
    assertThat(reload(late).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(reload(arrived).getStatus()).isEqualTo(AttendanceStatus.ARRIVED);
    assertThat(reload(arrived).getVersion()).isZero();
    assertThat(reload(lateArrived).getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);
    assertThat(reload(lateArrived).getArrivedAt()).isEqualTo(ARRIVED_LATE_AT);
    assertThat(reload(lateArrived).getVersion()).isZero();
  }

  @Test
  @DisplayName("같은 시각에 두 번 돌아도 결과가 같고, 두 번째 실행은 참석 행을 다시 쓰지 않는다")
  void runAt_twiceAtSameTime_idempotent() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(LATE_FROM);

    // when
    int failed = scheduler.runAt(LATE_FROM);

    // then
    assertThat(failed).isZero();
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.LATE);
    assertThat(reload(ready).getVersion()).isEqualTo(1L);
  }

  @Test
  @DisplayName("닫힌 회차는 다음 실행의 대상이 아니고 참석 행도 다시 쓰지 않는다")
  void runAt_afterClosed_meetingNotProcessedAgain() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(ABSENT_FROM);

    // when
    scheduler.runAt(ABSENT_FROM.plusSeconds(60));

    // then
    assertThat(attendanceDeadlineService.findMeetingIdsToProcess(ABSENT_FROM.plusSeconds(60)))
        .isEmpty();
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(reload(ready).getVersion()).isEqualTo(1L);
  }

  @Test
  @DisplayName("유예 끝에 LATE가 된 뒤 결석 시각에 다시 돌면 ABSENT가 되고 회차가 닫힌다")
  void runAt_lateThenAbsent_twoRuns() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(LATE_FROM);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(reload(ready).getVersion()).isEqualTo(2L);
  }

  @Test
  @DisplayName("삭제된 그룹의 회차는 결석 시각이 지나도 처리하지 않는다")
  void runAt_deletedGroup_meetingUntouched() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    MeetingGroup group = meetingGroupRepository.findById(meeting.getGroup().getId()).orElseThrow();
    group.delete(MutableClockConfig.NOW);
    meetingGroupRepository.save(group);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @Test
  @DisplayName("한 회차의 처리는 다른 회차의 참석 행을 바꾸지 않는다 (아직 시작 전인 회차는 그대로)")
  void runAt_otherMeetingNotStarted_untouched() {
    // given
    Meeting started = saveMeeting(MEETING_DATE, LocalTime.of(19, 0));
    Meeting later = saveMeeting(MEETING_DATE, LocalTime.of(21, 0));
    Attendance startedReady = saveAttendance(started, AttendanceStatus.READY);
    Attendance laterReady = saveAttendance(later, AttendanceStatus.READY);

    // when
    scheduler.runAt(LATE_FROM);

    // then
    assertThat(reload(startedReady).getStatus()).isEqualTo(AttendanceStatus.LATE);
    assertThat(reload(laterReady).getStatus()).isEqualTo(AttendanceStatus.READY);
    assertThat(statusOf(later)).isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("같은 시각의 두 회차 중 삭제된 그룹의 회차는 참석 행도 그대로다 (처리는 자기 회차의 참석 행만 읽는다)")
  void runAt_deletedGroupMeetingAlongsideActive_deletedAttendanceUntouched() {
    // given: 둘 다 결석 시각이 지났지만 하나는 그룹이 삭제돼 처리 대상이 아니다
    Meeting active = saveMeeting();
    Meeting deleted = saveMeeting();
    Attendance activeReady = saveAttendance(active, AttendanceStatus.READY);
    Attendance deletedReady = saveAttendance(deleted, AttendanceStatus.READY);
    MeetingGroup group = meetingGroupRepository.findById(deleted.getGroup().getId()).orElseThrow();
    group.delete(MutableClockConfig.NOW);
    meetingGroupRepository.save(group);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(statusOf(active)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(reload(activeReady).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(statusOf(deleted)).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(reload(deletedReady).getStatus()).isEqualTo(AttendanceStatus.READY);
    assertThat(reload(deletedReady).getVersion()).isZero();
  }

  @Test
  @DisplayName("이미 CLOSED인 회차를 직접 처리해도(다른 인스턴스가 먼저 닫음) 예외 없이 아무것도 바꾸지 않는다")
  void process_closedMeeting_noop() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(ABSENT_FROM);

    // when
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM.plusSeconds(60));

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    assertThat(reload(ready).getVersion()).isEqualTo(1L);
  }

  @Test
  @DisplayName("대상을 고른 뒤 그룹이 삭제된 회차를 처리하면 아무것도 바꾸지 않는다")
  void process_groupDeletedAfterLookup_noop() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    assertThat(attendanceDeadlineService.findMeetingIdsToProcess(ABSENT_FROM))
        .containsExactly(meeting.getId());
    MeetingGroup group = meetingGroupRepository.findById(meeting.getGroup().getId()).orElseThrow();
    group.delete(MutableClockConfig.NOW);
    meetingGroupRepository.save(group);

    // when
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @Test
  @DisplayName("run()은 주입받은 서버 시각으로 판정한다")
  void run_usesServerClock() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    mutableClock.setInstant(LATE_FROM);

    // when
    scheduler.run();

    // then
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.LATE);
  }

  @Test
  @DisplayName("없는 회차 id를 처리하면 아무것도 하지 않는다")
  void process_missingMeeting_noop() {
    // given
    Meeting meeting = saveMeeting();

    // when
    attendanceDeadlineService.process(meeting.getId() + 1000, ABSENT_FROM);

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("아직 시작하지 않은 회차 id를 직접 처리해도 바꾸지 않는다")
  void process_notStartedMeeting_noop() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);

    // when
    attendanceDeadlineService.process(meeting.getId(), MEETING_AT.minusNanos(1000));

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(reload(ready).getStatus()).isEqualTo(AttendanceStatus.READY);
  }

  @Test
  @DisplayName("테스트 설정에서는 매분 도는 스케줄러 빈을 등록하지 않는다")
  void schedulerBean_disabledInTests() {
    // when & then
    assertThat(context.getBeansOfType(AttendanceDeadlineScheduler.class)).isEmpty();
  }

  @Test
  @DisplayName("@Scheduled 처리가 켜져 있다 (@EnableScheduling)")
  void scheduling_enabled() {
    // when & then
    assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isNotEmpty();
  }
}
