package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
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
 * 면제의 마지막 방어: 애플리케이션의 중복 검사를 지나쳐도 부분 유니크 인덱스 위반을 {@code ALREADY_WAIVED}(409)로 응답하는지 본다.
 * 그룹 잠금과 중복 검사가 먼저 막아 보통은 이 경로를 타지 않으므로, 중복 검사를 spy 로 꺼서 재현한다. (spy 때문에 별도 컨텍스트)
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineWaiveUniqueIndexFallbackTest {

  @MockitoSpyBean private FineLedgerRepository fineLedgerRepository;
  @Autowired private FineCommandService fineCommandService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  @Test
  @DisplayName("중복 검사를 지나친 두 번째 면제는 부분 유니크 인덱스에 걸려 ALREADY_WAIVED가 되고 WAIVE는 1행 그대로다")
  void waive_appCheckBypassed_uniqueIndexMapsToAlreadyWaived() {
    // given: 지각 3,000 + 결석 6,000 (두 번째 면제도 잔액 검사는 통과: 6,000 ≥ 3,000)
    User owner = userRepository.save(User.create("방장"));
    User member = userRepository.save(User.create("멤버"));
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 12, 4),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    groupMemberRepository.save(GroupMember.member(group, member));
    Long lateId = charge(group, member, true);
    charge(group, member, false);
    doReturn(false).when(fineLedgerRepository).existsWaiveByChargeId(anyLong());
    fineCommandService.waive(owner.getId(), group.getId(), lateId);

    // when & then
    assertThatThrownBy(() -> fineCommandService.waive(owner.getId(), group.getId(), lateId))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.ALREADY_WAIVED);
    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from fine_ledger where type = 'WAIVE'", Long.class))
        .isEqualTo(1L);
  }

  private Long charge(MeetingGroup group, User user, boolean late) {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance attendance = Attendance.ready(meeting, user);
    if (late) {
      attendance.arrive(Instant.parse("2026-12-04T10:10:00Z"), 37.4979, 127.0276);
    } else {
      attendance.applyDeadlines(Instant.parse("2026-12-04T11:00:00Z"));
    }
    attendanceRepository.save(attendance);
    return fineLedgerRepository
        .save(FineLedger.charge(attendance, Instant.parse("2026-12-04T11:00:00Z")))
        .getId();
  }
}
