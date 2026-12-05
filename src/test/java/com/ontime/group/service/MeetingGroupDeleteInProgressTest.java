package com.ontime.group.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.domain.Weekday;
import com.ontime.group.domain.Weekdays;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 진행 중인 회차가 있는 그룹의 삭제 거절(#36)을 실제 DB와 지각/결석 처리로 검증한다.
 *
 * <p>"진행 중" = 시작했고(약속 시각 정각부터) 아직 CLOSED가 아닌 회차. 스케줄러가 아직 시작 처리하지 않은 SCHEDULED 회차도
 * 포함한다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class MeetingGroupDeleteInProgressTest {

  // 약속 2026-12-31(목) 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분, 지각비 3,000원. (기대값은 손으로 계산한 상수)
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 31);
  private static final Instant MEETING_AT = Instant.parse("2026-12-31T10:00:00Z");
  private static final Instant DURING_MEETING = Instant.parse("2026-12-31T10:30:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");
  private static final long ABSENT_FINE = 6000L;

  @Autowired private MeetingGroupService meetingGroupService;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MutableClock clock;
  @Autowired private PlatformTransactionManager transactionManager;

  private User owner;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
  }

  @AfterEach
  void tearDown() {
    // 지각/결석 처리가 원장(append-only) 행을 만들므로 전체 테이블을 비운다.
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 준비 ----

  /** 방장 한 명과 회차 하나(방장 READY)인 일회성 그룹. */
  private Meeting saveOneTimeMeeting() {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", 37.4979, 127.0276),
                MEETING_DATE,
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
    return meeting;
  }

  private Long groupIdOf(Meeting meeting) {
    return meeting.getGroup().getId();
  }

  private MeetingGroup findGroup(Long groupId) {
    return meetingGroupRepository.findById(groupId).orElseThrow();
  }

  private MeetingStatus statusOf(Meeting meeting) {
    return meetingRepository.findById(meeting.getId()).orElseThrow().getStatus();
  }

  private void assertRejectedAsInProgress(Long groupId) {
    assertThatThrownBy(() -> meetingGroupService.delete(owner.getId(), groupId))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.GROUP_HAS_ONGOING_MEETING);
    assertThat(findGroup(groupId).getDeletedAt()).isNull();
  }

  // ---- 시작 경계 ----

  @Test
  @DisplayName("약속 시각 1마이크로초 전에는 시작 전이라 삭제된다")
  void delete_justBeforeMeetingAt_deleted() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    Instant justBefore = MEETING_AT.minus(1, ChronoUnit.MICROS);
    clock.setInstant(justBefore);

    // when
    meetingGroupService.delete(owner.getId(), groupIdOf(meeting));

    // then
    assertThat(findGroup(groupIdOf(meeting)).getDeletedAt()).isEqualTo(justBefore);
  }

  @Test
  @DisplayName("약속 시각 정각에는 스케줄러가 아직 시작 처리하지 않은 SCHEDULED 회차여도 진행 중으로 보고 거절한다")
  void delete_atMeetingAtBeforeSchedulerRuns_rejected() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    clock.setInstant(MEETING_AT);

    // when & then
    assertRejectedAsInProgress(groupIdOf(meeting));
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("스케줄러가 시작 처리한 ONGOING 회차가 있으면 거절한다")
  void delete_ongoingMeeting_rejected() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    attendanceDeadlineService.process(meeting.getId(), DURING_MEETING);
    clock.setInstant(DURING_MEETING);
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);

    // when & then
    assertRejectedAsInProgress(groupIdOf(meeting));
  }

  @Test
  @DisplayName("ONGOING 회차는 서버 시각이 약속 시각 전이어도(인스턴스 간 시계 차이) 진행 중으로 보고 거절한다")
  void delete_ongoingMeetingWhileServerClockBehind_rejected() {
    // given: 시계가 앞선 인스턴스의 스케줄러가 시작 처리했고, 삭제 요청을 받은 인스턴스는 아직 약속 시각 전
    Meeting meeting = saveOneTimeMeeting();
    attendanceDeadlineService.process(meeting.getId(), MEETING_AT);
    clock.setInstant(MEETING_AT.minusSeconds(1));

    // when & then
    assertRejectedAsInProgress(groupIdOf(meeting));
  }

  // ---- 종료 경계 ----

  @Test
  @DisplayName("결석 시각 정각이 지나도 스케줄러가 CLOSED로 바꾸기 전에는 거절한다 (아직 결석 벌금이 부과되지 않음)")
  void delete_atAbsentTimeBeforeClose_rejected() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    attendanceDeadlineService.process(meeting.getId(), DURING_MEETING);
    clock.setInstant(ABSENT_FROM);
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);

    // when & then
    assertRejectedAsInProgress(groupIdOf(meeting));
    assertThat(fineLedgerRepository.findByMeetingId(meeting.getId())).isEmpty();
  }

  @Test
  @DisplayName("결석 시각 정각에 스케줄러가 처리해 CLOSED가 되면 삭제된다")
  void delete_afterMeetingClosed_deleted() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);
    clock.setInstant(ABSENT_FROM);
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);

    // when
    meetingGroupService.delete(owner.getId(), groupIdOf(meeting));

    // then
    assertThat(findGroup(groupIdOf(meeting)).getDeletedAt()).isEqualTo(ABSENT_FROM);
  }

  @Test
  @DisplayName("약속 도중 삭제를 시도해도 결석 벌금은 부과되고, 회차가 끝난 뒤 삭제해도 원장이 남는다")
  void delete_attemptedDuringMeeting_absentFineStillChargedAndKept() {
    // given: 약속 도중 방장의 삭제가 거절됐다
    Meeting meeting = saveOneTimeMeeting();
    Long groupId = groupIdOf(meeting);
    attendanceDeadlineService.process(meeting.getId(), DURING_MEETING);
    clock.setInstant(DURING_MEETING);
    assertRejectedAsInProgress(groupId);

    // when: 결석 시각 정각에 스케줄러가 처리한 뒤 다시 삭제한다
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);
    clock.setInstant(ABSENT_FROM);
    meetingGroupService.delete(owner.getId(), groupId);

    // then
    assertThat(fineLedgerRepository.findByMeetingId(meeting.getId()))
        .extracting(l -> l.getUser().getId(), FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(owner.getId(), ChargeReason.ABSENT, ABSENT_FINE));
  }

  // ---- 여러 회차, 다른 그룹 ----

  @Test
  @DisplayName("정기 모임은 지난 회차가 CLOSED이고 남은 회차가 시작 전이면 삭제된다")
  void delete_recurringWithClosedPastAndUpcomingMeetings_deleted() {
    // given: 2026-12-30(수), 12-31(목) 19:00 KST 두 회차. 첫 회차는 끝나 CLOSED, 둘째는 시작 전
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createRecurring(
                "스터디",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 12, 30),
                MEETING_DATE,
                Weekdays.of(List.of(Weekday.WED, Weekday.THU)),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    Instant firstAt = MEETING_AT.minus(1, ChronoUnit.DAYS);
    Meeting first = meetingRepository.save(Meeting.recurringOf(group, firstAt));
    Meeting second = meetingRepository.save(Meeting.recurringOf(group, MEETING_AT));
    attendanceDeadlineService.process(first.getId(), firstAt.plusSeconds(3600));
    Instant betweenMeetings = MEETING_AT.minusSeconds(3600);
    clock.setInstant(betweenMeetings);

    // when
    meetingGroupService.delete(owner.getId(), group.getId());

    // then
    assertThat(statusOf(first)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(statusOf(second)).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(findGroup(group.getId()).getDeletedAt()).isEqualTo(betweenMeetings);
  }

  @Test
  @DisplayName("다른 그룹의 진행 중인 회차는 삭제를 막지 않는다")
  void delete_otherGroupHasMeetingInProgress_deleted() {
    // given: 같은 약속 시각의 두 그룹 중 다른 그룹 회차만 시작했다
    Meeting other = saveOneTimeMeeting();
    attendanceDeadlineService.process(other.getId(), DURING_MEETING);
    MeetingGroup mine =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "내 모임",
                Place.of("강남역", 37.4979, 127.0276),
                MEETING_DATE.plusDays(1),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(mine, owner));
    meetingRepository.save(Meeting.oneTimeOf(mine));
    clock.setInstant(DURING_MEETING);

    // when
    meetingGroupService.delete(owner.getId(), mine.getId());

    // then
    assertThat(findGroup(mine.getId()).getDeletedAt()).isEqualTo(DURING_MEETING);
    assertThat(findGroup(groupIdOf(other)).getDeletedAt()).isNull();
  }

  // ---- 스케줄러와의 경합 ----

  @Test
  @DisplayName("스케줄러가 회차를 잠그고 시작 처리를 커밋하기 전이어도, 삭제는 기다리지 않고 거절된다")
  void delete_whileSchedulerHoldsMeetingLockUncommitted_rejectedWithoutWaiting()
      throws Exception {
    // given: 스케줄러 트랜잭션이 회차 행을 FOR UPDATE 로 잠그고 ONGOING 으로 바꾼 채 커밋하지 않았다
    Meeting meeting = saveOneTimeMeeting();
    Long groupId = groupIdOf(meeting);
    clock.setInstant(MEETING_AT);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    try {
      Future<?> scheduler =
          executor.submit(
              () ->
                  tx.executeWithoutResult(
                      s -> {
                        attendanceDeadlineService.process(meeting.getId(), MEETING_AT);
                        meetingRepository.flush();
                        locked.countDown();
                        try {
                          release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 스케줄러가 잠금을 쥔 동안 삭제한다. 회차 잠금을 기다린다면 release 전까지 끝나지 않아 get 이 시간 초과로 실패한다.
      Future<?> delete =
          executor.submit(() -> meetingGroupService.delete(owner.getId(), groupId));
      Throwable thrown = catchThrowable(() -> delete.get(5, TimeUnit.SECONDS));

      // then: 커밋 전이라 삭제 쪽은 SCHEDULED 를 보지만, 약속 시각으로 진행 중이라 거절한다
      assertThat(thrown)
          .isInstanceOf(ExecutionException.class)
          .cause()
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.GROUP_HAS_ONGOING_MEETING);
      assertThat(findGroup(groupId).getDeletedAt()).isNull();

      release.countDown();
      scheduler.get(30, TimeUnit.SECONDS);
      assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }
}
