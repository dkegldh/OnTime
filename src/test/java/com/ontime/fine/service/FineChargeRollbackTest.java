package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.reset;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineScheduler;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.support.DatabaseCleaner;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 부과가 실패하면 같은 회차 트랜잭션의 전이(회차 시작/종료, 참석 ABSENT)도 함께 롤백되는지 본다. 롤백되지 않으면 부과 없이 닫힌
 * 회차가 생기고, 닫힌 회차는 다시 처리하지 않으므로 벌금이 영영 빠진다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineChargeRollbackTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 결석 판정 60분 → 11:00Z
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");

  @MockitoSpyBean private FineChargeService fineChargeService;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private Clock clock;

  private AttendanceDeadlineScheduler scheduler;

  @BeforeEach
  void setUp() {
    scheduler = new AttendanceDeadlineScheduler(attendanceDeadlineService, clock);
  }

  @AfterEach
  void tearDown() {
    reset(fineChargeService);
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  /** 2026-12-31 19:00 KST 회차에 READY 멤버 한 명을 등록한다. */
  private Attendance saveReadyMeeting() {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 12, 31),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    return attendanceRepository.save(
        Attendance.ready(meeting, userRepository.save(User.create("멤버"))));
  }

  /** {@code failingMeetingId} 회차의 참석 행이 넘어올 때만 부과가 실패하게 한다. */
  private void failChargeFor(Long failingMeetingId) {
    willAnswer(
            invocation -> {
              List<Attendance> confirmed = invocation.getArgument(0);
              if (confirmed.stream()
                  .anyMatch(a -> a.getMeeting().getId().equals(failingMeetingId))) {
                throw new IllegalStateException("부과 실패");
              }
              return invocation.callRealMethod();
            })
        .given(fineChargeService)
        .chargeConfirmed(any(), any());
  }

  private MeetingStatus statusOf(Long meetingId) {
    return meetingRepository.findById(meetingId).orElseThrow().getStatus();
  }

  @Test
  @DisplayName("부과가 실패하면 회차는 SCHEDULED, 참석 행은 READY(버전 0) 그대로 롤백되고 원장도 비어 있다")
  void runAt_chargeFails_wholeMeetingRolledBack() {
    // given
    Attendance attendance = saveReadyMeeting();
    Long meetingId = attendance.getMeeting().getId();
    failChargeFor(meetingId);

    // when
    int failed = scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(failed).isEqualTo(1);
    assertThat(statusOf(meetingId)).isEqualTo(MeetingStatus.SCHEDULED);
    Attendance unchanged = attendanceRepository.findById(attendance.getId()).orElseThrow();
    assertThat(unchanged.getStatus()).isEqualTo(AttendanceStatus.READY);
    assertThat(unchanged.getVersion()).isZero();
    assertThat(fineLedgerRepository.findByMeetingId(meetingId)).isEmpty();
  }

  @Test
  @DisplayName("부과에 실패해 롤백된 회차는 다음 실행에서 닫히고 결석비가 부과된다")
  void runAt_afterChargeFailure_nextRunClosesAndCharges() {
    // given
    Attendance attendance = saveReadyMeeting();
    Long meetingId = attendance.getMeeting().getId();
    failChargeFor(meetingId);
    scheduler.runAt(ABSENT_FROM);
    reset(fineChargeService);

    // when
    int failed = scheduler.runAt(ABSENT_FROM.plusSeconds(60));

    // then
    assertThat(failed).isZero();
    assertThat(statusOf(meetingId)).isEqualTo(MeetingStatus.CLOSED);
    assertThat(fineLedgerRepository.findByMeetingId(meetingId))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getAmount)
        .containsExactly(tuple(attendance.getId(), 6000L));
  }

  @Test
  @DisplayName("한 회차의 부과가 실패해도 다른 회차는 닫히고 결석비가 부과된다 (회차 단위 트랜잭션)")
  void runAt_chargeFailsForOneMeeting_otherMeetingClosedAndCharged() {
    // given
    Attendance failing = saveReadyMeeting();
    Attendance other = saveReadyMeeting();
    failChargeFor(failing.getMeeting().getId());

    // when
    int failed = scheduler.runAt(ABSENT_FROM);

    // then
    assertThat(failed).isEqualTo(1);
    assertThat(statusOf(failing.getMeeting().getId())).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(fineLedgerRepository.findByMeetingId(failing.getMeeting().getId())).isEmpty();
    assertThat(statusOf(other.getMeeting().getId())).isEqualTo(MeetingStatus.CLOSED);
    assertThat(fineLedgerRepository.findByMeetingId(other.getMeeting().getId()))
        .extracting(l -> l.getAttendance().getId(), FineLedger::getAmount)
        .containsExactly(tuple(other.getId(), 6000L));
  }
}
