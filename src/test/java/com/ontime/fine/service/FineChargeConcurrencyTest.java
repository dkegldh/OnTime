package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.FineLedger;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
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
import java.util.List;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 애플리케이션의 중복 검사를 두 트랜잭션이 동시에 통과해도 부분 유니크 인덱스가 두 번째 부과를 막는지 본다. (회차 잠금이 빠지거나
 * 스케줄러 밖에서 부과가 불려도 DB가 마지막으로 막는다)
 *
 * <p>스레드마다 별도 트랜잭션이어야 경합이 재현되므로 클래스에 {@code @Transactional} 을 붙이지 않는다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineChargeConcurrencyTest {

  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-31T10:10:00Z");
  private static final Instant CHARGED_AT = Instant.parse("2026-12-31T10:11:00Z");

  @Autowired private FineChargeService fineChargeService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;

  private Long attendanceId;

  @BeforeEach
  void setUp() {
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
    Attendance attendance = Attendance.ready(meeting, userRepository.save(User.create("멤버")));
    attendance.arrive(ARRIVED_LATE_AT, 37.4979, 127.0276);
    attendanceId = attendanceRepository.save(attendance).getId();
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  /** 새 트랜잭션에서 참석 행을 읽어 부과한다. {@code beforeCommit} 은 커밋 직전에 실행된다. */
  private int chargeInNewTransaction(Runnable beforeCommit) {
    return new TransactionTemplate(transactionManager)
        .execute(
            status -> {
              Attendance attendance = attendanceRepository.findById(attendanceId).orElseThrow();
              int charged = fineChargeService.chargeConfirmed(List.of(attendance), CHARGED_AT);
              beforeCommit.run();
              return charged;
            });
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Test
  @DisplayName("두 트랜잭션이 모두 '아직 CHARGE 없음'을 본 뒤 부과해도 부분 유니크 인덱스가 나중 쪽을 거절해 1건만 남는다")
  void chargeConfirmed_bothPassAppCheck_uniqueIndexKeepsOne() throws Exception {
    // given
    CountDownLatch firstInserted = new CountDownLatch(1);
    CountDownLatch commitFirst = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);

    // when: 첫 트랜잭션이 CHARGE 를 넣고 커밋 전에 멈춘 사이, 둘째 트랜잭션이 검사(커밋 안 된 행은 안 보임)를 통과하고 넣는다
    Future<Integer> first =
        executor.submit(
            () ->
                chargeInNewTransaction(
                    () -> {
                      firstInserted.countDown();
                      await(commitFirst);
                    }));
    await(firstInserted);
    Future<Integer> second = executor.submit(() -> chargeInNewTransaction(() -> {}));
    // 둘째가 검사를 마치고 INSERT 에서 첫째의 인덱스 항목을 기다리게 될 시간을 준다
    Thread.sleep(500);
    commitFirst.countDown();

    // then
    assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(1);
    Exception secondFailure = null;
    try {
      second.get(30, TimeUnit.SECONDS);
    } catch (java.util.concurrent.ExecutionException e) {
      secondFailure = (Exception) e.getCause();
    }
    executor.shutdown();
    assertThat(secondFailure)
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining(FineLedger.UNIQUE_CHARGE_PER_ATTENDANCE);
    assertThat(jdbcTemplate.queryForObject("select count(*) from fine_ledger", Long.class))
        .isEqualTo(1L);
  }
}
