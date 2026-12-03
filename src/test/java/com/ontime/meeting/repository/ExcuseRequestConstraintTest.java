package com.ontime.meeting.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.TestcontainersConfiguration;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.ExcuseRequest;
import com.ontime.meeting.domain.Meeting;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 빠지기 신청의 DB 제약(부분 유니크 인덱스, CHECK, CASCADE FK)을 실제 PostgreSQL 로 검증한다. 애플리케이션 검사를 거치지 않는
 * SQL 로도 막히는지 본다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class ExcuseRequestConstraintTest {

  private static final Instant AT = Instant.parse("2026-12-01T03:00:00Z");

  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Attendance attendance;

  @BeforeEach
  void setUp() {
    User user = userRepository.save(User.create("멤버"));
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
    attendance = attendanceRepository.save(Attendance.ready(meeting, user));
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  /** 신청 행을 SQL 로 직접 넣는다. (애플리케이션 검사를 거치지 않는 경로) */
  private void insertRaw(Long attendanceId, String status, Instant decidedAt) {
    jdbcTemplate.update(
        "insert into excuse_requests"
            + " (attendance_id, status, decided_at, version, created_at, updated_at)"
            + " values (?, ?, ?, 0, ?, ?)",
        attendanceId,
        status,
        decidedAt == null ? null : Timestamp.from(decidedAt),
        Timestamp.from(AT),
        Timestamp.from(AT));
  }

  private void insertRaw(String status, Instant decidedAt) {
    insertRaw(attendance.getId(), status, decidedAt);
  }

  private long requestCount() {
    return jdbcTemplate.queryForObject("select count(*) from excuse_requests", Long.class);
  }

  @Test
  @DisplayName("같은 참석 행에 PENDING 신청을 두 번 넣으면 부분 유니크 인덱스가 거절한다")
  void pendingTwice_rejectedByPartialUniqueIndex() {
    // given
    insertRaw("PENDING", null);

    // when & then
    assertThatThrownBy(() -> insertRaw("PENDING", null))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining(ExcuseRequest.UNIQUE_PENDING_PER_ATTENDANCE);
    assertThat(requestCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("처리된 신청(거절·취소)은 같은 참석 행에 여러 개여도 되고, 그 위에 PENDING 하나를 더 넣을 수 있다")
  void decidedRequests_doNotBlockNewPending() {
    // given
    insertRaw("REJECTED", AT);
    insertRaw("CANCELED", AT);
    insertRaw("REJECTED", AT);

    // when
    insertRaw("PENDING", null);

    // then
    assertThat(requestCount()).isEqualTo(4);
  }

  @Test
  @DisplayName("PENDING인데 처리 시각이 있으면 CHECK가 거절한다")
  void pendingWithDecidedAt_rejectedByCheck() {
    // when & then
    assertThatThrownBy(() -> insertRaw("PENDING", AT))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_excuse_requests_decided");
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("처리된 신청인데 처리 시각이 없으면 CHECK가 거절한다")
  void decidedWithoutDecidedAt_rejectedByCheck() {
    // when & then
    assertThatThrownBy(() -> insertRaw("APPROVED", null))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_excuse_requests_decided");
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("저장 상태에 없는 값(EXPIRED 포함)은 CHECK가 거절한다. 만료는 저장하지 않는다")
  void unknownStatus_rejectedByCheck() {
    // when & then
    assertThatThrownBy(() -> insertRaw("EXPIRED", AT))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("excuse_requests_status_check");
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("참석 행을 SQL로 지우면 그 신청도 DB가 함께 지운다 (ON DELETE CASCADE)")
  void deleteAttendance_cascadesToRequests() {
    // given
    insertRaw("REJECTED", AT);
    insertRaw("PENDING", null);

    // when
    jdbcTemplate.update("delete from attendances where id = ?", attendance.getId());

    // then
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("없는 참석 행을 가리키는 신청은 FK가 거절하고, 위반 제약 이름은 서비스가 판별하는 이름이다")
  void missingAttendance_rejectedByNamedForeignKey() {
    // when & then
    assertThatThrownBy(() -> insertRaw(attendance.getId() + 1000, "PENDING", null))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining(ExcuseRequest.FK_ATTENDANCE);
    assertThat(requestCount()).isZero();
  }
}
