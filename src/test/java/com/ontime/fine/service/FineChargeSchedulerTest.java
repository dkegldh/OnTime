package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.domain.FineLedgerType;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.ArriveRequest;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineScheduler;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.meeting.service.MeetingService;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 지각/결석 스케줄러가 확정된 참석 행에 벌금을 부과하는지 실제 DB로 검증한다. 테스트 설정은 매분 도는 스케줄러를 끄므로 스케줄러
 * 객체를 직접 만들어 {@link AttendanceDeadlineScheduler#runAt} 을 호출한다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineChargeSchedulerTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분, 지각비 3,000원. (기대값은 손으로 계산한 상수)
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 31);
  private static final Instant MEETING_AT = Instant.parse("2026-12-31T10:00:00Z");
  private static final Instant LATE_FROM = Instant.parse("2026-12-31T10:05:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");
  private static final long LATE_FINE = 3000L;
  private static final long ABSENT_FINE = 6000L;

  private static final Instant DEPARTED_AT = Instant.parse("2026-12-31T09:30:00Z");
  private static final Instant ARRIVED_ON_TIME_AT = Instant.parse("2026-12-31T09:58:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-31T10:10:00Z");
  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private MeetingService meetingService;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MutableClock mutableClock;
  @Autowired private Clock clock;

  private AttendanceDeadlineScheduler scheduler;

  @BeforeEach
  void setUp() {
    mutableClock.setInstant(MutableClockConfig.NOW);
    scheduler = new AttendanceDeadlineScheduler(attendanceDeadlineService, clock);
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 준비 ----

  private Meeting saveMeeting(FineRule fineRule) {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", LAT, LNG),
                MEETING_DATE,
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                fineRule,
                MutableClockConfig.NOW));
    return meetingRepository.save(Meeting.oneTimeOf(group));
  }

  private Meeting saveMeeting() {
    return saveMeeting(FineRule.money(LATE_FINE));
  }

  private User saveMember(Meeting meeting, String nickname) {
    User user = userRepository.save(User.create(nickname));
    groupMemberRepository.save(GroupMember.member(meeting.getGroup(), user));
    return user;
  }

  /** 회차에 {@code status} 인 참석 행을 만든다. 상태는 엔티티의 전이 메서드로 만든다. */
  private Attendance saveAttendance(Meeting meeting, User user, AttendanceStatus status) {
    Attendance attendance = Attendance.ready(meeting, user);
    switch (status) {
      case READY -> {}
      case MOVING -> attendance.depart(DEPARTED_AT);
      case ARRIVED -> attendance.arrive(ARRIVED_ON_TIME_AT, LAT, LNG);
      case LATE -> attendance.markLate(LATE_FROM);
      case LATE_ARRIVED -> attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
      case EXCUSED -> ReflectionTestUtils.setField(attendance, "status", AttendanceStatus.EXCUSED);
      default -> throw new IllegalArgumentException(status.name());
    }
    return attendanceRepository.save(attendance);
  }

  private Attendance saveAttendance(Meeting meeting, AttendanceStatus status) {
    return saveAttendance(meeting, saveMember(meeting, "멤버-" + status), status);
  }

  private List<FineLedger> ledgersOf(Meeting meeting) {
    return fineLedgerRepository.findByMeetingId(meeting.getId());
  }

  private MeetingStatus statusOf(Meeting meeting) {
    return meetingRepository.findById(meeting.getId()).orElseThrow().getStatus();
  }

  // ---- 부과 대상과 금액 ----

  @Test
  @DisplayName("결석 시각에 돌면 READY/MOVING/LATE는 결석 6,000원, 지각 도착은 3,000원이 부과되고 정시 도착과 빠지기는 부과되지 않는다")
  void runAt_absentDeadline_chargesConfirmedOnly() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);
    Attendance moving = saveAttendance(meeting, AttendanceStatus.MOVING);
    Attendance late = saveAttendance(meeting, AttendanceStatus.LATE);
    Attendance lateArrived = saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);
    saveAttendance(meeting, AttendanceStatus.ARRIVED);
    saveAttendance(meeting, AttendanceStatus.EXCUSED);

    // when
    int failed = scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(failed).isZero();
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getType, FineLedger::getReason, FineLedger::getAmount)
        .containsExactlyInAnyOrder(
            tuple(ready.getId(), FineLedgerType.CHARGE, ChargeReason.ABSENT, ABSENT_FINE),
            tuple(moving.getId(), FineLedgerType.CHARGE, ChargeReason.ABSENT, ABSENT_FINE),
            tuple(late.getId(), FineLedgerType.CHARGE, ChargeReason.ABSENT, ABSENT_FINE),
            tuple(lateArrived.getId(), FineLedgerType.CHARGE, ChargeReason.LATE, LATE_FINE));
  }

  @Test
  @DisplayName("열린 회차에 부과되지 않은 ABSENT 행이 있으면(정상 흐름에서는 생기지 않음) 다음 실행에서 결석비를 부과한다 (방어)")
  void process_ongoingMeetingWithUnchargedAbsent_charged() {
    // given: 회차는 ONGOING 이고, 결석으로 확정됐지만 원장에 없는 행
    Meeting meeting = saveMeeting();
    Attendance absent = saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(LATE_FROM);
    Attendance loaded = attendanceRepository.findById(absent.getId()).orElseThrow();
    ReflectionTestUtils.setField(loaded, "status", AttendanceStatus.ABSENT);
    attendanceRepository.save(loaded);

    // when: 결석 시각 전 실행 (READY/MOVING/LATE 전이로는 ABSENT 가 생기지 않는 시각)
    scheduler.runAt(LATE_FROM.plusSeconds(60));

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(absent.getId(), ChargeReason.ABSENT, ABSENT_FINE));
  }

  @Test
  @DisplayName("원장 행은 참석 행의 그룹, 회차, 사용자를 가리키고 생성 시각은 판정한 서버 시각이다")
  void runAt_chargeReferencesAndCreatedAt() {
    // given
    Meeting meeting = saveMeeting();
    User user = saveMember(meeting, "결석자");
    saveAttendance(meeting, user, AttendanceStatus.READY);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    FineLedger ledger = ledgersOf(meeting).get(0);
    assertThat(ledger.getGroup().getId()).isEqualTo(meeting.getGroup().getId());
    assertThat(ledger.getMeeting().getId()).isEqualTo(meeting.getId());
    assertThat(ledger.getUser().getId()).isEqualTo(user.getId());
    assertThat(ledger.getCreatedAt()).isEqualTo(ABSENT_FROM);
  }

  @Test
  @DisplayName("스케줄러보다 먼저 도착해 LATE를 거치지 않은 지각 도착도 다음 실행에서 지각비가 부과되고, 회차는 아직 열려 있다")
  void runAt_lateArrivedBeforeScheduler_chargedWhileOngoing() {
    // given: 스케줄러가 한 번도 돌지 않은 채 10:10에 지각 도착
    Meeting meeting = saveMeeting();
    Attendance lateArrived = saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);

    // when
    scheduler.runAt(ARRIVED_LATE_AT.plusSeconds(50));

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.ONGOING);
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(lateArrived.getId(), ChargeReason.LATE, LATE_FINE));
  }

  @Test
  @DisplayName("LATE(아직 도착 전)인 동안에는 부과하지 않는다")
  void runAt_lateNotArrived_notCharged() {
    // given
    Meeting meeting = saveMeeting();
    Attendance ready = saveAttendance(meeting, AttendanceStatus.READY);

    // when: 유예 끝과 결석 1초 전에 돈다
    scheduler.runAt(LATE_FROM);
    scheduler.runAt(ABSENT_FROM.minusSeconds(1));

    // then
    assertThat(attendanceRepository.findById(ready.getId()).orElseThrow().getStatus())
        .isEqualTo(AttendanceStatus.LATE);
    assertThat(ledgersOf(meeting)).isEmpty();
  }

  @Test
  @DisplayName("LATE였다가 도착하면 지각비 1건만 부과되고, 회차를 닫을 때 결석으로 다시 부과되지 않는다")
  void runAt_lateThenArrives_singleLateCharge() {
    // given: 스케줄러가 LATE로 바꾼 뒤 사용자가 도착 버튼을 누른다
    Meeting meeting = saveMeeting();
    User user = saveMember(meeting, "지각자");
    Attendance attendance = saveAttendance(meeting, user, AttendanceStatus.READY);
    scheduler.runAt(LATE_FROM);
    mutableClock.setInstant(ARRIVED_LATE_AT);
    meetingService.arrive(user.getId(), meeting.getId(), new ArriveRequest(LAT, LNG));

    // when
    scheduler.runAt(ARRIVED_LATE_AT.plusSeconds(50));
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(statusOf(meeting)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(attendance.getId(), ChargeReason.LATE, LATE_FINE));
  }

  @Test
  @DisplayName("유예 끝에 LATE가 되고 결석 시각에 ABSENT가 된 행은 결석비 1건만 부과된다 (LATE 단계에서 지각비 없음)")
  void runAt_lateThenAbsent_singleAbsentCharge() {
    // given
    Meeting meeting = saveMeeting();
    Attendance attendance = saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(LATE_FROM);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(attendance.getId(), ChargeReason.ABSENT, ABSENT_FINE));
  }

  @Test
  @DisplayName("회차가 열려 있는 동안 여러 번 돌아도 지각 도착 행에 지각비는 한 번만 부과되고 실행은 실패하지 않는다")
  void runAt_repeatedWhileOngoing_noDuplicateCharge() {
    // given
    Meeting meeting = saveMeeting();
    saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);
    scheduler.runAt(ARRIVED_LATE_AT.plusSeconds(50));
    Long firstId = ledgersOf(meeting).get(0).getId();

    // when
    int failedSecond = scheduler.runAt(ARRIVED_LATE_AT.plusSeconds(110));
    int failedThird = scheduler.runAt(ARRIVED_LATE_AT.plusSeconds(170));

    // then: 이미 부과한 행을 애플리케이션이 걸러 실패 없이 끝난다. (거르지 않으면 유니크 인덱스에 막혀 매번 실패한다)
    assertThat(failedSecond).isZero();
    assertThat(failedThird).isZero();
    assertThat(ledgersOf(meeting)).extracting(FineLedger::getId).containsExactly(firstId);
  }

  @Test
  @DisplayName("같은 결석 시각에 다시 처리해도(닫힌 회차) 결석비가 중복되지 않는다")
  void process_closedMeetingAgain_noDuplicateCharge() {
    // given
    Meeting meeting = saveMeeting();
    saveAttendance(meeting, AttendanceStatus.READY);
    scheduler.runAt(ABSENT_FROM);

    // when
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);

    // then
    assertThat(ledgersOf(meeting)).hasSize(1);
  }

  @Test
  @DisplayName("벌칙(TEXT) 그룹은 결석과 지각 도착을 금액 0으로 기록하고 사유로 구분한다")
  void runAt_textGroup_zeroAmountWithReason() {
    // given
    Meeting meeting = saveMeeting(FineRule.text("커피 사기"));
    Attendance absent = saveAttendance(meeting, AttendanceStatus.READY);
    Attendance lateArrived = saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getReason, FineLedger::getAmount)
        .containsExactlyInAnyOrder(
            tuple(absent.getId(), ChargeReason.ABSENT, 0L),
            tuple(lateArrived.getId(), ChargeReason.LATE, 0L));
  }

  @Test
  @DisplayName("금액은 회차 스냅샷 기준이다: 회차를 만든 뒤 그룹 지각비가 바뀌어도 회차의 3,000원으로 매긴다")
  void runAt_groupRuleChangedAfterMeetingCreated_usesSnapshot() {
    // given
    Meeting meeting = saveMeeting();
    saveAttendance(meeting, AttendanceStatus.READY);
    MeetingGroup group = meetingGroupRepository.findById(meeting.getGroup().getId()).orElseThrow();
    ReflectionTestUtils.setField(group, "fineRule", FineRule.money(9999));
    meetingGroupRepository.save(group);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(ledgersOf(meeting)).extracting(FineLedger::getAmount).containsExactly(ABSENT_FINE);
  }

  @Test
  @DisplayName("그룹을 나간 멤버도 이미 시작한 회차의 참석 행이 남아 있으면 부과된다")
  void runAt_memberLeftAfterStart_stillCharged() {
    // given: 그룹 멤버 행 없이 참석 행만 남은 사용자 (시작 뒤 나감)
    Meeting meeting = saveMeeting();
    User leaver = userRepository.save(User.create("나간 멤버"));
    Attendance attendance = saveAttendance(meeting, leaver, AttendanceStatus.READY);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(ledgersOf(meeting))
        .extracting(l -> l.getAttendance().getId(), l -> l.getUser().getId())
        .containsExactly(tuple(attendance.getId(), leaver.getId()));
  }

  @Test
  @DisplayName("삭제된 그룹의 회차는 결석 시각이 지나도 부과하지 않는다")
  void runAt_deletedGroup_notCharged() {
    // given
    Meeting meeting = saveMeeting();
    saveAttendance(meeting, AttendanceStatus.READY);
    saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);
    MeetingGroup group = meetingGroupRepository.findById(meeting.getGroup().getId()).orElseThrow();
    group.delete(MutableClockConfig.NOW);
    meetingGroupRepository.save(group);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(ledgersOf(meeting)).isEmpty();
  }

  @Test
  @DisplayName("한 회차의 부과는 다른 회차의 참석 행에 부과하지 않는다")
  void runAt_chargesOnlyOwnMeeting() {
    // given: 시작한 회차와, 같은 시각이지만 그룹이 삭제돼 처리하지 않는 회차에 모두 지각 도착이 있다
    Meeting active = saveMeeting();
    Meeting deleted = saveMeeting();
    Attendance activeLate = saveAttendance(active, AttendanceStatus.LATE_ARRIVED);
    saveAttendance(deleted, AttendanceStatus.LATE_ARRIVED);
    MeetingGroup group = meetingGroupRepository.findById(deleted.getGroup().getId()).orElseThrow();
    group.delete(MutableClockConfig.NOW);
    meetingGroupRepository.save(group);

    // when
    scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(ledgersOf(active))
        .extracting(l -> l.getAttendance().getId())
        .containsExactly(activeLate.getId());
    assertThat(ledgersOf(deleted)).isEmpty();
    assertThat(jdbcTemplate.queryForObject("select count(*) from fine_ledger", Long.class))
        .isEqualTo(1L);
  }

  @Test
  @DisplayName("약속 시각 전에는 지각 도착 행이 있어도(테스트용 데이터) 회차를 처리하지 않아 부과하지 않는다")
  void runAt_beforeMeetingAt_notCharged() {
    // given
    Meeting meeting = saveMeeting();
    saveAttendance(meeting, AttendanceStatus.LATE_ARRIVED);

    // when
    scheduler.runAt(MEETING_AT.minusSeconds(1));

    // then
    assertThat(ledgersOf(meeting)).isEmpty();
  }
}
