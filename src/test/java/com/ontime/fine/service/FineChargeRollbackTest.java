package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.reset;

import com.ontime.TestcontainersConfiguration;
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
import org.junit.jupiter.api.AfterEach;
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

  @AfterEach
  void tearDown() {
    reset(fineChargeService);
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  @Test
  @DisplayName("부과가 실패하면 회차는 SCHEDULED, 참석 행은 READY 그대로 롤백되고, 다음 실행에서 닫히며 부과된다")
  void process_chargeFails_wholeMeetingRolledBackThenRetried() {
    // given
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
    Attendance attendance =
        attendanceRepository.save(Attendance.ready(meeting, userRepository.save(User.create("멤버"))));
    AttendanceDeadlineScheduler scheduler =
        new AttendanceDeadlineScheduler(attendanceDeadlineService, clock);
    willThrow(new IllegalStateException("부과 실패"))
        .given(fineChargeService)
        .chargeConfirmed(any(), any());

    // when
    int failed = scheduler.runAt(ABSENT_FROM);

    // then: 전이까지 모두 롤백
    assertThat(failed).isEqualTo(1);
    assertThat(meetingRepository.findById(meeting.getId()).orElseThrow().getStatus())
        .isEqualTo(MeetingStatus.SCHEDULED);
    Attendance unchanged = attendanceRepository.findById(attendance.getId()).orElseThrow();
    assertThat(unchanged.getStatus()).isEqualTo(AttendanceStatus.READY);
    assertThat(unchanged.getVersion()).isZero();
    assertThat(fineLedgerRepository.findByMeetingId(meeting.getId())).isEmpty();

    // when: 부과가 다시 되면 다음 실행에서 처리된다
    reset(fineChargeService);
    scheduler.runAt(ABSENT_FROM.plusSeconds(60));

    // then
    assertThat(meetingRepository.findById(meeting.getId()).orElseThrow().getStatus())
        .isEqualTo(MeetingStatus.CLOSED);
    assertThat(fineLedgerRepository.findByMeetingId(meeting.getId())).hasSize(1);
  }
}
