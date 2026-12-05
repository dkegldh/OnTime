package com.ontime.group.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.dto.FineSummaryResponse;
import com.ontime.fine.dto.MemberFineSummary;
import com.ontime.fine.service.FineQueryService;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.domain.Weekday;
import com.ontime.group.domain.Weekdays;
import com.ontime.group.dto.UpdateMeetingGroupRequest;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.ArriveRequest;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.meeting.service.MeetingService;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 그룹 규칙 수정(#57)이 시작 전 회차의 스냅샷에만 반영되는지 실제 DB와 지각/결석 처리로 검증한다.
 *
 * <p>"시작 전" = SCHEDULED 이고 약속 시각이 서버 시각보다 뒤. 약속 시각 정각부터는 시작한 회차라 바꾸지 않는다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class MeetingGroupRuleUpdateTest {

  // 약속 2026-12-31(목) 19:00 KST = 10:00Z. 처음 규칙: 강남역, 유예 5분, 결석 판정 60분, 반경 200m, 지각비 3,000원.
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 31);
  private static final Instant MEETING_AT = Instant.parse("2026-12-31T10:00:00Z");
  private static final Instant DURING_MEETING = Instant.parse("2026-12-31T10:30:00Z");

  // 바꿀 규칙: 역삼역, 유예 10분, 결석 판정 90분, 반경 300m, 지각비 5,000원
  private static final double YEOKSAM_LAT = 37.5006;
  private static final double YEOKSAM_LNG = 127.0364;
  private static final UpdateMeetingGroupRequest NEW_RULES =
      new UpdateMeetingGroupRequest(
          null, "역삼역", YEOKSAM_LAT, YEOKSAM_LNG, 10, 90, 300, null, 5000L, null);

  @Autowired private MeetingGroupService meetingGroupService;
  @Autowired private MeetingService meetingService;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private FineQueryService fineQueryService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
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

  private static Place gangnam() {
    return Place.of("강남역", 37.4979, 127.0276);
  }

  /** 방장 한 명과 회차 하나(방장 READY)인 일회성 그룹. */
  private Meeting saveOneTimeMeeting(LocalDate date) {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                gangnam(),
                date,
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
    return meeting;
  }

  private Meeting saveOneTimeMeeting() {
    return saveOneTimeMeeting(MEETING_DATE);
  }

  private Long groupIdOf(Meeting meeting) {
    return meeting.getGroup().getId();
  }

  private Meeting reload(Meeting meeting) {
    return meetingRepository.findById(meeting.getId()).orElseThrow();
  }

  private MeetingGroup findGroup(Long groupId) {
    return meetingGroupRepository.findById(groupId).orElseThrow();
  }

  /** 회차 스냅샷이 처음 규칙(강남역, 5/60/200, MONEY 3,000원) 그대로인지. */
  private void assertOriginalSnapshot(Meeting meeting) {
    Meeting current = reload(meeting);
    assertThat(current.getPlace().getName()).isEqualTo("강남역");
    assertThat(current.getPlace().getLatitude()).isEqualTo(37.4979);
    assertThat(current.getPlace().getLongitude()).isEqualTo(127.0276);
    assertThat(current.getArrivalRule().getGraceMinutes()).isEqualTo(5);
    assertThat(current.getArrivalRule().getAbsentAfterMinutes()).isEqualTo(60);
    assertThat(current.getArrivalRule().getArrivalRadiusM()).isEqualTo(200);
    assertThat(current.getFineRule().getFineType()).isEqualTo(FineType.MONEY);
    assertThat(current.getFineRule().getFineAmount()).isEqualTo(3000L);
  }

  /** 회차 스냅샷이 바꾼 규칙(역삼역, 10/90/300, MONEY 5,000원)인지. */
  private void assertNewSnapshot(Meeting meeting) {
    Meeting current = reload(meeting);
    assertThat(current.getPlace().getName()).isEqualTo("역삼역");
    assertThat(current.getPlace().getLatitude()).isEqualTo(YEOKSAM_LAT);
    assertThat(current.getPlace().getLongitude()).isEqualTo(YEOKSAM_LNG);
    assertThat(current.getArrivalRule().getGraceMinutes()).isEqualTo(10);
    assertThat(current.getArrivalRule().getAbsentAfterMinutes()).isEqualTo(90);
    assertThat(current.getArrivalRule().getArrivalRadiusM()).isEqualTo(300);
    assertThat(current.getFineRule().getFineType()).isEqualTo(FineType.MONEY);
    assertThat(current.getFineRule().getFineAmount()).isEqualTo(5000L);
  }

  private void assertGroupHasNewRules(Long groupId) {
    MeetingGroup group = findGroup(groupId);
    assertThat(group.getPlace().getName()).isEqualTo("역삼역");
    assertThat(group.getArrivalRule().getGraceMinutes()).isEqualTo(10);
    assertThat(group.getFineRule().getFineAmount()).isEqualTo(5000L);
  }

  // ---- 시작 경계 ----

  @Test
  @DisplayName("약속 시각 1마이크로초 전에 바꾸면 시작 전 회차라 스냅샷에 반영된다")
  void update_justBeforeMeetingAt_appliedToMeeting() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    clock.setInstant(MEETING_AT.minus(1, ChronoUnit.MICROS));

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(meeting), NEW_RULES);

    // then
    assertNewSnapshot(meeting);
    assertThat(reload(meeting).getStatus()).isEqualTo(MeetingStatus.SCHEDULED);
    assertGroupHasNewRules(groupIdOf(meeting));
  }

  @Test
  @DisplayName("약속 시각 정각에는 스케줄러가 아직 시작 처리하지 않은 SCHEDULED 회차여도 바꾸지 않고, 그룹 규칙만 바뀐다")
  void update_atMeetingAtBeforeSchedulerRuns_meetingUnchanged() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    clock.setInstant(MEETING_AT);

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(meeting), NEW_RULES);

    // then
    assertOriginalSnapshot(meeting);
    assertThat(reload(meeting).getStatus()).isEqualTo(MeetingStatus.SCHEDULED);
    assertGroupHasNewRules(groupIdOf(meeting));
  }

  @Test
  @DisplayName("ONGOING 회차는 서버 시각이 약속 시각 전이어도(인스턴스 간 시계 차이) 바꾸지 않는다")
  void update_ongoingMeetingWhileServerClockBehind_meetingUnchanged() {
    // given: 시계가 앞선 인스턴스의 스케줄러가 시작 처리했고, 수정 요청을 받은 인스턴스는 아직 약속 시각 전
    Meeting meeting = saveOneTimeMeeting();
    attendanceDeadlineService.process(meeting.getId(), MEETING_AT);
    clock.setInstant(MEETING_AT.minusSeconds(1));

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(meeting), NEW_RULES);

    // then
    assertOriginalSnapshot(meeting);
    assertThat(reload(meeting).getStatus()).isEqualTo(MeetingStatus.ONGOING);
  }

  @Test
  @DisplayName("진행 중(ONGOING) 회차는 바꾸지 않아, 결석 판정과 결석 벌금이 처음 규칙(60분, 3,000원 × 2)대로다")
  void update_duringMeeting_absentJudgedWithOriginalRules() {
    // given: 약속 도중 결석 판정 시간을 90분, 지각비를 5,000원으로 바꾼다
    Meeting meeting = saveOneTimeMeeting();
    attendanceDeadlineService.process(meeting.getId(), DURING_MEETING);
    clock.setInstant(DURING_MEETING);
    meetingGroupService.update(owner.getId(), groupIdOf(meeting), NEW_RULES);

    // when: 처음 규칙의 결석 시각(약속 + 60분) 정각에 스케줄러가 처리한다
    attendanceDeadlineService.process(meeting.getId(), MEETING_AT.plusSeconds(3600));

    // then
    assertOriginalSnapshot(meeting);
    assertThat(reload(meeting).getStatus()).isEqualTo(MeetingStatus.CLOSED);
    MemberFineSummary summary =
        fineQueryService.summary(owner.getId(), groupIdOf(meeting)).members().get(0);
    assertThat(summary.absentCount()).isEqualTo(1);
    assertThat(summary.chargedAmount()).isEqualTo(6000L);
  }

  // ---- 여러 회차, 다른 그룹 ----

  /** 2026-12-30(수), 12-31(목) 19:00 KST 두 회차인 정기 모임. 방장은 두 회차에 READY. */
  private List<Meeting> saveRecurringMeetings() {
    return saveRecurringMeetings(FineRule.money(3000));
  }

  private List<Meeting> saveRecurringMeetings(FineRule fineRule) {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createRecurring(
                "스터디",
                gangnam(),
                LocalDate.of(2026, 12, 30),
                MEETING_DATE,
                Weekdays.of(List.of(Weekday.WED, Weekday.THU)),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                fineRule,
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    Meeting first = meetingRepository.save(Meeting.recurringOf(group, MEETING_AT.minus(1, ChronoUnit.DAYS)));
    Meeting second = meetingRepository.save(Meeting.recurringOf(group, MEETING_AT));
    attendanceRepository.save(Attendance.ready(first, owner));
    attendanceRepository.save(Attendance.ready(second, owner));
    return List.of(first, second);
  }

  @Test
  @DisplayName("정기 모임은 끝난(CLOSED) 회차는 그대로 두고 시작 전 회차에만 반영한다")
  void update_recurringWithClosedAndUpcoming_onlyUpcomingChanged() {
    // given: 첫 회차는 결석 시각에 처리돼 CLOSED, 둘째는 시작 전
    List<Meeting> meetings = saveRecurringMeetings();
    Meeting first = meetings.get(0);
    Meeting second = meetings.get(1);
    attendanceDeadlineService.process(first.getId(), first.getMeetingAt().plusSeconds(3600));
    clock.setInstant(MEETING_AT.minusSeconds(3600));

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(first), NEW_RULES);

    // then
    assertThat(reload(first).getStatus()).isEqualTo(MeetingStatus.CLOSED);
    assertOriginalSnapshot(first);
    assertNewSnapshot(second);
  }

  @Test
  @DisplayName("다른 그룹의 시작 전 회차는 바꾸지 않는다")
  void update_otherGroupsUpcomingMeeting_unchanged() {
    // given
    Meeting mine = saveOneTimeMeeting();
    Meeting other = saveOneTimeMeeting(MEETING_DATE.plusDays(1));

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(mine), NEW_RULES);

    // then
    assertNewSnapshot(mine);
    assertOriginalSnapshot(other);
  }

  @Test
  @DisplayName("이름만 바꾸면 시작 전 회차의 스냅샷도 그대로다")
  void update_nameOnly_meetingUnchanged() {
    // given
    Meeting meeting = saveOneTimeMeeting();

    // when
    meetingGroupService.update(
        owner.getId(), groupIdOf(meeting), UpdateMeetingGroupRequest.nameOnly("토요일 모임"));

    // then
    assertThat(findGroup(groupIdOf(meeting)).getName()).isEqualTo("토요일 모임");
    assertOriginalSnapshot(meeting);
  }

  @Test
  @DisplayName("출발 버튼이 열린 시작 전 회차에도 반영되어, 이미 출발한 멤버의 도착은 새 장소·반경으로 판정한다")
  void update_afterButtonOpen_movingMemberArrivesAtNewPlace() {
    // given: 약속 1시간 전에 출발했고, 그 뒤 장소를 역삼역으로 바꿨다
    Meeting meeting = saveOneTimeMeeting();
    Instant oneHourBefore = MEETING_AT.minusSeconds(3600);
    clock.setInstant(oneHourBefore);
    meetingService.depart(owner.getId(), meeting.getId());
    meetingGroupService.update(owner.getId(), groupIdOf(meeting), NEW_RULES);

    // when: 새 장소에서 도착 버튼을 누른다 (처음 장소 강남역에서 약 900m, 처음 반경 200m 밖)
    meetingService.arrive(
        owner.getId(), meeting.getId(), new ArriveRequest(YEOKSAM_LAT, YEOKSAM_LNG));

    // then
    assertThat(
            attendanceRepository
                .findWithUserByMeetingIdAndUserId(meeting.getId(), owner.getId())
                .orElseThrow()
                .getStatus())
        .isEqualTo(AttendanceStatus.ARRIVED);
  }

  // ---- 벌금 종류 변경 ----

  @Test
  @DisplayName("MONEY에서 TEXT로 바꿔도 지난 회차의 결석 벌금 집계는 회차 스냅샷(MONEY) 기준 그대로다")
  void update_moneyToText_pastSummaryUnchanged() {
    // given: 첫 회차(MONEY 3,000원)에 결석해 6,000원이 부과됐다
    List<Meeting> meetings = saveRecurringMeetings();
    Meeting first = meetings.get(0);
    Meeting second = meetings.get(1);
    attendanceDeadlineService.process(first.getId(), first.getMeetingAt().plusSeconds(3600));
    clock.setInstant(MEETING_AT.minusSeconds(3600));
    UpdateMeetingGroupRequest toText =
        new UpdateMeetingGroupRequest(
            null, null, null, null, null, null, null, FineType.TEXT, null, "커피 사기");

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(first), toText);

    // then: 집계는 그대로, 시작 전 회차만 TEXT
    FineSummaryResponse summary = fineQueryService.summary(owner.getId(), groupIdOf(first));
    MemberFineSummary mine = summary.members().get(0);
    assertThat(mine.absentCount()).isEqualTo(1);
    assertThat(mine.penaltyCount()).isZero();
    assertThat(mine.chargedAmount()).isEqualTo(6000L);
    assertThat(mine.balance()).isEqualTo(6000L);
    assertThat(summary.fineType()).isEqualTo(FineType.TEXT);
    assertThat(reload(first).getFineRule().getFineType()).isEqualTo(FineType.MONEY);
    Meeting upcoming = reload(second);
    assertThat(upcoming.getFineRule().getFineType()).isEqualTo(FineType.TEXT);
    assertThat(upcoming.getFineRule().getFineAmount()).isZero();
    assertThat(upcoming.getFineRule().getPenaltyText()).isEqualTo("커피 사기");
  }

  @Test
  @DisplayName("TEXT에서 MONEY로 바꿔도 지난 회차의 결석은 회차 스냅샷(TEXT) 기준 벌칙 2회 그대로다")
  void update_textToMoney_pastPenaltyCountUnchanged() {
    // given: 첫 회차(TEXT)에 결석했다
    List<Meeting> meetings = saveRecurringMeetings(FineRule.text("커피 사기"));
    Meeting first = meetings.get(0);
    Meeting second = meetings.get(1);
    attendanceDeadlineService.process(first.getId(), first.getMeetingAt().plusSeconds(3600));
    clock.setInstant(MEETING_AT.minusSeconds(3600));
    UpdateMeetingGroupRequest toMoney =
        new UpdateMeetingGroupRequest(
            null, null, null, null, null, null, null, FineType.MONEY, 3000L, null);

    // when
    meetingGroupService.update(owner.getId(), groupIdOf(first), toMoney);

    // then: 집계는 그대로, 시작 전 회차만 MONEY
    FineSummaryResponse summary = fineQueryService.summary(owner.getId(), groupIdOf(first));
    MemberFineSummary mine = summary.members().get(0);
    assertThat(mine.absentCount()).isEqualTo(1);
    assertThat(mine.penaltyCount()).isEqualTo(2);
    assertThat(mine.chargedAmount()).isZero();
    assertThat(mine.balance()).isZero();
    assertThat(summary.fineType()).isEqualTo(FineType.MONEY);
    assertThat(reload(first).getFineRule().getFineType()).isEqualTo(FineType.TEXT);
    Meeting upcoming = reload(second);
    assertThat(upcoming.getFineRule().getFineType()).isEqualTo(FineType.MONEY);
    assertThat(upcoming.getFineRule().getFineAmount()).isEqualTo(3000L);
    assertThat(upcoming.getFineRule().getPenaltyText()).isNull();
  }

  // ---- 스케줄러와의 경합 ----

  @Test
  @DisplayName("수정이 시작 전으로 판정한 뒤 스케줄러가 회차를 ONGOING으로 커밋하면, 수정은 커밋된 상태를 다시 확인해 그 회차를 바꾸지 않는다")
  void update_whileSchedulerStartsMeeting_startedMeetingUnchanged() throws Exception {
    // given: 스케줄러 트랜잭션이 회차 행을 FOR UPDATE 로 잠그고 ONGOING 으로 바꾼 채 커밋하지 않았다.
    // 수정 요청의 서버 시각은 약속 시각 1µs 전이라 시작 전 회차로 판정한다 (인스턴스 간 시계 차이)
    Meeting meeting = saveOneTimeMeeting();
    Long groupId = groupIdOf(meeting);
    clock.setInstant(MEETING_AT.minus(1, ChronoUnit.MICROS));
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

      // when: 스케줄러가 잠금을 쥔 동안 수정한다. 조건부 UPDATE 가 회차 행 잠금을 기다린다
      Future<?> update =
          executor.submit(() -> meetingGroupService.update(owner.getId(), groupId, NEW_RULES));
      assertThat(catchThrowable(() -> update.get(1, TimeUnit.SECONDS)))
          .isInstanceOf(TimeoutException.class);
      release.countDown();
      scheduler.get(30, TimeUnit.SECONDS);
      update.get(30, TimeUnit.SECONDS);

      // then: 시작한 회차는 처음 규칙 그대로이고, 그룹 규칙은 바뀌었다
      assertThat(reload(meeting).getStatus()).isEqualTo(MeetingStatus.ONGOING);
      assertOriginalSnapshot(meeting);
      assertGroupHasNewRules(groupId);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  // ---- 그룹 수정·삭제와의 경합 (@Version) ----

  @Test
  @DisplayName("규칙 수정이 커밋되기 전에 삭제가 먼저 커밋되면, 규칙 수정이 낙관적 락으로 실패하고 회차 스냅샷 변경도 롤백된다")
  void update_deleteCommitsFirst_updateFailsAndMeetingRolledBack() throws Exception {
    // given: 규칙 수정 트랜잭션이 그룹을 읽고 회차 스냅샷까지 바꾼 채 커밋하지 않았다.
    // 그룹 행 UPDATE 는 커밋 때 나가므로(벌크 UPDATE 가 flush 하지 않음) 삭제가 그룹 행 잠금에 막히지 않는다.
    Meeting meeting = saveOneTimeMeeting();
    Long groupId = groupIdOf(meeting);
    CountDownLatch updated = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    try {
      Future<?> update =
          executor.submit(
              () ->
                  tx.executeWithoutResult(
                      s -> {
                        meetingGroupService.update(owner.getId(), groupId, NEW_RULES);
                        updated.countDown();
                        try {
                          release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(updated.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 그 사이 삭제가 커밋되고, 규칙 수정이 커밋된다
      executor.submit(() -> meetingGroupService.delete(owner.getId(), groupId)).get(5, TimeUnit.SECONDS);
      release.countDown();
      Throwable thrown = catchThrowable(() -> update.get(30, TimeUnit.SECONDS));

      // then
      assertThat(thrown).hasCauseInstanceOf(ObjectOptimisticLockingFailureException.class);
      MeetingGroup group = findGroup(groupId);
      assertThat(group.getDeletedAt()).isEqualTo(MutableClockConfig.NOW);
      assertThat(group.getPlace().getName()).isEqualTo("강남역");
      assertOriginalSnapshot(meeting);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("규칙 수정이 커밋되기 전에 이름 수정이 먼저 커밋되면, 규칙 수정이 낙관적 락으로 실패하고 회차 스냅샷 변경도 롤백된다")
  void update_renameCommitsFirst_ruleUpdateFailsAndMeetingRolledBack() throws Exception {
    // given: 규칙 수정 트랜잭션이 그룹을 읽고 회차 스냅샷까지 바꾼 채 커밋하지 않았다.
    // 그룹 행 UPDATE 는 커밋 때 나가므로(벌크 UPDATE 가 flush 하지 않음) 이름 수정이 그룹 행 잠금에 막히지 않는다.
    Meeting meeting = saveOneTimeMeeting();
    Long groupId = groupIdOf(meeting);
    CountDownLatch updated = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    try {
      Future<?> ruleUpdate =
          executor.submit(
              () ->
                  tx.executeWithoutResult(
                      s -> {
                        meetingGroupService.update(owner.getId(), groupId, NEW_RULES);
                        updated.countDown();
                        try {
                          release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(updated.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 그 사이 이름 수정이 커밋되고, 규칙 수정이 커밋된다
      executor
          .submit(
              () ->
                  meetingGroupService.update(
                      owner.getId(), groupId, UpdateMeetingGroupRequest.nameOnly("토요일 모임")))
          .get(5, TimeUnit.SECONDS);
      release.countDown();
      Throwable thrown = catchThrowable(() -> ruleUpdate.get(30, TimeUnit.SECONDS));

      // then: 이름 수정이 남고, 규칙은 그룹과 회차 모두 처음 그대로다
      assertThat(thrown).hasCauseInstanceOf(ObjectOptimisticLockingFailureException.class);
      MeetingGroup group = findGroup(groupId);
      assertThat(group.getName()).isEqualTo("토요일 모임");
      assertThat(group.getPlace().getName()).isEqualTo("강남역");
      assertThat(group.getArrivalRule().getGraceMinutes()).isEqualTo(5);
      assertOriginalSnapshot(meeting);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("삭제가 그룹을 읽은 뒤 규칙 수정이 먼저 커밋되면, 삭제가 낙관적 락으로 실패하고 수정이 유지된다")
  void delete_updateCommitsFirst_deleteFailsAndRulesKept() throws Exception {
    // given: 삭제 트랜잭션이 그룹을 읽고 삭제 시각을 기록한 채 커밋하지 않았다
    Meeting meeting = saveOneTimeMeeting();
    Long groupId = groupIdOf(meeting);
    CountDownLatch deleted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    try {
      Future<?> delete =
          executor.submit(
              () ->
                  tx.executeWithoutResult(
                      s -> {
                        meetingGroupService.delete(owner.getId(), groupId);
                        deleted.countDown();
                        try {
                          release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(deleted.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 그 사이 규칙 수정이 커밋되고, 삭제가 커밋된다
      meetingGroupService.update(owner.getId(), groupId, NEW_RULES);
      release.countDown();
      Throwable thrown = catchThrowable(() -> delete.get(30, TimeUnit.SECONDS));

      // then
      assertThat(thrown).hasCauseInstanceOf(ObjectOptimisticLockingFailureException.class);
      assertThat(findGroup(groupId).getDeletedAt()).isNull();
      assertGroupHasNewRules(groupId);
      assertNewSnapshot(meeting);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("삭제된 그룹의 규칙은 바꿀 수 없다 (GROUP_NOT_FOUND)")
  void update_deletedGroup_rejectedAndMeetingUnchanged() {
    // given
    Meeting meeting = saveOneTimeMeeting();
    meetingGroupService.delete(owner.getId(), groupIdOf(meeting));

    // when & then
    assertThatThrownBy(() -> meetingGroupService.update(owner.getId(), groupIdOf(meeting), NEW_RULES))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.GROUP_NOT_FOUND);
    assertOriginalSnapshot(meeting);
  }
}
