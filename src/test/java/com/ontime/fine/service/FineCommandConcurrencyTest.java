package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 면제·납부의 동시 요청. 잔액 검사를 여러 요청이 동시에 통과해 잔액이 음수가 되거나 같은 CHARGE 가 두 번 면제되지 않는지 본다. 그룹 행
 * 잠금({@code SELECT ... FOR NO KEY UPDATE})이 같은 그룹의 기록을 하나씩 진행하게 해야 한다.
 *
 * <p>스레드마다 별도 트랜잭션이어야 경합이 재현되므로 클래스에 {@code @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서
 * 정리한다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineCommandConcurrencyTest {

  private static final int THREADS = 10;

  // 약속 2026-12-04 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분, 지각비 3,000원 (결석 6,000원)
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");
  private static final Instant LATE_FROM = Instant.parse("2026-12-04T10:05:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");

  @Autowired private FineCommandService fineCommandService;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbcTemplate;

  private User owner;
  private User member;
  private MeetingGroup group;

  @BeforeEach
  void setUp() {
    owner = userRepository.save(User.create("방장"));
    member = userRepository.save(User.create("멤버"));
    group =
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
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private Long chargeLate() {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance attendance = Attendance.ready(meeting, member);
    attendance.arrive(ARRIVED_LATE_AT, 37.4979, 127.0276);
    attendanceRepository.save(attendance);
    return fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM)).getId();
  }

  private Long chargeAbsent() {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance attendance = Attendance.ready(meeting, member);
    attendance.markLate(LATE_FROM);
    attendance.markAbsent(ABSENT_FROM);
    attendanceRepository.save(attendance);
    return fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM)).getId();
  }

  /** 작업들을 각자의 스레드에서 동시에 시작하고, 결과(성공 값 또는 예외)를 모은다. */
  private List<Object> runConcurrently(List<Callable<?>> tasks) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
    try {
      CountDownLatch ready = new CountDownLatch(tasks.size());
      CountDownLatch start = new CountDownLatch(1);
      List<Object> results = new CopyOnWriteArrayList<>();
      List<Future<?>> futures = new ArrayList<>();
      for (Callable<?> task : tasks) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  start.await();
                  try {
                    results.add(task.call());
                  } catch (Exception e) {
                    results.add(e);
                  }
                  return null;
                }));
      }
      ready.await();
      start.countDown();
      for (Future<?> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
      return results;
    } finally {
      executor.shutdownNow();
    }
  }

  /** 결과를 종류별로 센다. 성공은 "OK", BusinessException 은 ErrorCode, 그 밖의 예외는 클래스. */
  private static Map<Object, Integer> countByKind(List<Object> results) {
    Map<Object, Integer> counts = new ConcurrentHashMap<>();
    for (Object result : results) {
      Object kind;
      if (result instanceof BusinessException e) {
        kind = e.getErrorCode();
      } else if (result instanceof Exception e) {
        kind = e.getClass();
      } else {
        kind = "OK";
      }
      counts.merge(kind, 1, Integer::sum);
    }
    return counts;
  }

  private long balance() {
    return fineLedgerRepository.balanceOf(group.getId(), member.getId());
  }

  private long countOf(String type) {
    return jdbcTemplate.queryForObject(
        "select count(*) from fine_ledger where type = ?", Long.class, type);
  }

  @Test
  @DisplayName("잔액 전액(9,000원) 납부를 동시에 10번 기록하면 1번만 저장되고 나머지는 PAYMENT_EXCEEDS_BALANCE, 잔액은 0이다")
  void pay_fullBalanceConcurrently_recordedOnce() throws Exception {
    // given
    chargeLate();
    chargeAbsent();
    List<Callable<?>> tasks = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      tasks.add(() -> fineCommandService.recordPayment(owner.getId(), group.getId(), member.getId(), 9000));
    }

    // when
    List<Object> results = runConcurrently(tasks);

    // then
    Map<Object, Integer> counts = countByKind(results);
    assertThat(counts).containsOnlyKeys("OK", ErrorCode.PAYMENT_EXCEEDS_BALANCE);
    assertThat(counts).containsEntry("OK", 1);
    assertThat(countOf("PAYMENT")).isEqualTo(1);
    assertThat(balance()).isZero();
  }

  @Test
  @DisplayName("1,000원 납부 10건이 동시에 와도 잔액(9,000원)을 넘는 1건만 거절되고 잔액은 0이다 (음수가 되지 않음)")
  void pay_partialPaymentsConcurrently_neverBelowZero() throws Exception {
    // given
    chargeLate();
    chargeAbsent();
    List<Callable<?>> tasks = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      tasks.add(() -> fineCommandService.recordPayment(owner.getId(), group.getId(), member.getId(), 1000));
    }

    // when
    List<Object> results = runConcurrently(tasks);

    // then
    Map<Object, Integer> counts = countByKind(results);
    assertThat(counts).containsEntry("OK", 9).containsEntry(ErrorCode.PAYMENT_EXCEEDS_BALANCE, 1);
    assertThat(countOf("PAYMENT")).isEqualTo(9);
    assertThat(balance()).isZero();
  }

  @Test
  @DisplayName("같은 CHARGE를 동시에 10번 면제하면 1번만 저장되고 나머지는 ALREADY_WAIVED다")
  void waive_sameChargeConcurrently_waivedOnce() throws Exception {
    // given
    Long lateId = chargeLate();
    chargeAbsent();
    List<Callable<?>> tasks = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      tasks.add(() -> fineCommandService.waive(owner.getId(), group.getId(), lateId));
    }

    // when
    List<Object> results = runConcurrently(tasks);

    // then
    Map<Object, Integer> counts = countByKind(results);
    assertThat(counts).containsOnlyKeys("OK", ErrorCode.ALREADY_WAIVED);
    assertThat(counts).containsEntry("OK", 1);
    assertThat(countOf("WAIVE")).isEqualTo(1);
    assertThat(balance()).isEqualTo(6000);
  }

  @RepeatedTest(5)
  @DisplayName("잔액 전액 납부와 면제가 동시에 오면 하나만 반영되고 잔액은 0 이상이다")
  void payAndWaive_concurrently_balanceNeverNegative() throws Exception {
    // given: 지각 3,000만 부과 → 잔액 3,000
    Long lateId = chargeLate();

    // when
    List<Object> results =
        runConcurrently(
            List.of(
                () -> fineCommandService.recordPayment(owner.getId(), group.getId(), member.getId(), 3000),
                () -> fineCommandService.waive(owner.getId(), group.getId(), lateId)));

    // then: 먼저 잠금을 얻은 쪽이 잔액을 0으로 만들고, 나중 쪽은 바뀐 잔액을 보고 거절된다
    Map<Object, Integer> counts = countByKind(results);
    assertThat(counts).containsEntry("OK", 1);
    assertThat(counts.keySet())
        .isSubsetOf("OK", ErrorCode.PAYMENT_EXCEEDS_BALANCE, ErrorCode.WAIVE_EXCEEDS_BALANCE);
    assertThat(balance()).isZero();
  }

  @Test
  @DisplayName("면제·납부가 그룹 잠금을 쥔 동안 다른 납부는 기다렸다가, 바뀐 잔액을 보고 판정한다")
  void pay_waitsForGroupLock_thenSeesUpdatedBalance() throws Exception {
    // given: 잔액 3,000. 첫 납부 트랜잭션이 3,000원을 기록하고 커밋 전에 멈춘다
    chargeLate();
    CountDownLatch recorded = new CountDownLatch(1);
    CountDownLatch commitFirst = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> first =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        fineCommandService.recordPayment(
                            owner.getId(), group.getId(), member.getId(), 3000);
                        recorded.countDown();
                        try {
                          commitFirst.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(recorded.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 두 번째 납부는 그룹 잠금을 기다린다
      Future<Object> second =
          executor.submit(
              () -> {
                try {
                  return fineCommandService.recordPayment(
                      owner.getId(), group.getId(), member.getId(), 3000);
                } catch (Exception e) {
                  return e;
                }
              });
      awaitBlockedSession();
      assertThat(second.isDone()).isFalse();
      commitFirst.countDown();
      first.get(10, TimeUnit.SECONDS);
      Object result = second.get(10, TimeUnit.SECONDS);

      // then: 잠금이 풀린 뒤 커밋된 잔액(0)을 보고 거절된다
      assertThat(result)
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.PAYMENT_EXCEEDS_BALANCE);
      assertThat(balance()).isZero();
    } finally {
      commitFirst.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("납부가 그룹 잠금을 쥔 동안 면제는 기다렸다가, 납부로 줄어든 잔액을 보고 WAIVE_EXCEEDS_BALANCE로 거절된다")
  void waive_waitsForPaymentLock_thenRejectedByUpdatedBalance() throws Exception {
    // given: 잔액 3,000. 납부 트랜잭션이 3,000원을 기록하고 커밋 전에 멈춘다
    Long lateId = chargeLate();
    CountDownLatch recorded = new CountDownLatch(1);
    CountDownLatch commitPayment = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> payment =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        fineCommandService.recordPayment(
                            owner.getId(), group.getId(), member.getId(), 3000);
                        recorded.countDown();
                        try {
                          commitPayment.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(recorded.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 면제는 그룹 잠금을 기다린다
      Future<Object> waive =
          executor.submit(
              () -> {
                try {
                  return fineCommandService.waive(owner.getId(), group.getId(), lateId);
                } catch (Exception e) {
                  return e;
                }
              });
      awaitBlockedSession();
      assertThat(waive.isDone()).isFalse();
      commitPayment.countDown();
      payment.get(10, TimeUnit.SECONDS);
      Object result = waive.get(10, TimeUnit.SECONDS);

      // then
      assertThat(result)
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.WAIVE_EXCEEDS_BALANCE);
      assertThat(countOf("WAIVE")).isZero();
      assertThat(balance()).isZero();
    } finally {
      commitPayment.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("면제가 그룹 잠금을 쥔 동안 납부는 기다렸다가, 면제로 줄어든 잔액을 보고 PAYMENT_EXCEEDS_BALANCE로 거절된다")
  void pay_waitsForWaiveLock_thenRejectedByUpdatedBalance() throws Exception {
    // given: 잔액 3,000. 면제 트랜잭션이 지각 3,000 을 면제하고 커밋 전에 멈춘다
    Long lateId = chargeLate();
    CountDownLatch recorded = new CountDownLatch(1);
    CountDownLatch commitWaive = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> waive =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        fineCommandService.waive(owner.getId(), group.getId(), lateId);
                        recorded.countDown();
                        try {
                          commitWaive.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(recorded.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 납부는 그룹 잠금을 기다린다
      Future<Object> payment =
          executor.submit(
              () -> {
                try {
                  return fineCommandService.recordPayment(
                      owner.getId(), group.getId(), member.getId(), 3000);
                } catch (Exception e) {
                  return e;
                }
              });
      awaitBlockedSession();
      assertThat(payment.isDone()).isFalse();
      commitWaive.countDown();
      waive.get(10, TimeUnit.SECONDS);
      Object result = payment.get(10, TimeUnit.SECONDS);

      // then
      assertThat(result)
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.PAYMENT_EXCEEDS_BALANCE);
      assertThat(countOf("PAYMENT")).isZero();
      assertThat(balance()).isZero();
    } finally {
      commitWaive.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("방장이 그룹 잠금을 쥔 동안에도 일반 멤버의 요청은 잠금을 기다리지 않고 바로 OWNER_ONLY로 거절된다")
  void member_doesNotWaitForGroupLock() throws Exception {
    // given: 방장의 납부 트랜잭션이 잠금을 쥐고 커밋 전에 멈춘다
    chargeLate();
    chargeAbsent();
    CountDownLatch recorded = new CountDownLatch(1);
    CountDownLatch commitFirst = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> first =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        fineCommandService.recordPayment(
                            owner.getId(), group.getId(), member.getId(), 1000);
                        recorded.countDown();
                        try {
                          commitFirst.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(recorded.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 잠금이 쥐어진 상태에서 일반 멤버가 납부를 기록한다
      Future<Object> memberRequest =
          executor.submit(
              () -> {
                try {
                  return fineCommandService.recordPayment(
                      member.getId(), group.getId(), member.getId(), 1000);
                } catch (Exception e) {
                  return e;
                }
              });

      // then: 첫 트랜잭션이 커밋하기 전에 끝난다
      Object result = memberRequest.get(5, TimeUnit.SECONDS);
      assertThat(result)
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.OWNER_ONLY);
      commitFirst.countDown();
      first.get(10, TimeUnit.SECONDS);
      assertThat(countOf("PAYMENT")).isEqualTo(1);
    } finally {
      commitFirst.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("권한 검사 뒤 잠금을 기다리는 사이 그룹이 삭제되면 GROUP_NOT_FOUND로 거절되고 원장이 늘지 않는다")
  void waive_groupDeletedWhileWaitingForLock_groupNotFound() throws Exception {
    // given: 그룹 삭제 트랜잭션이 그룹 행을 고치고 커밋 전에 멈춘다 (아직 커밋 전이라 권한 검사는 통과한다)
    Long lateId = chargeLate();
    CountDownLatch deleted = new CountDownLatch(1);
    CountDownLatch commitDelete = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> delete =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        jdbcTemplate.update(
                            "update meeting_groups set deleted_at = ? where id = ?",
                            java.sql.Timestamp.from(MutableClockConfig.NOW),
                            group.getId());
                        deleted.countDown();
                        try {
                          commitDelete.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(deleted.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 면제는 권한 검사를 통과하고 그룹 잠금에서 기다린다
      Future<Object> waive =
          executor.submit(
              () -> {
                try {
                  return fineCommandService.waive(owner.getId(), group.getId(), lateId);
                } catch (Exception e) {
                  return e;
                }
              });
      awaitBlockedSession();
      assertThat(waive.isDone()).isFalse();
      commitDelete.countDown();
      delete.get(10, TimeUnit.SECONDS);
      Object result = waive.get(10, TimeUnit.SECONDS);

      // then: 잠금이 풀린 뒤 삭제된 행은 deleted_at 조건에서 빠진다
      assertThat(result)
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.GROUP_NOT_FOUND);
      assertThat(countOf("WAIVE")).isZero();
    } finally {
      commitDelete.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("면제·납부가 그룹 잠금을 쥔 동안에도 같은 그룹의 회차 생성과 CHARGE 저장(스케줄러 경로)은 기다리지 않는다 (FOR NO KEY UPDATE)")
  void charge_doesNotWaitForGroupLock() throws Exception {
    // given: 납부 트랜잭션이 그룹 잠금을 쥐고 커밋 전에 멈춘다
    chargeLate();
    CountDownLatch recorded = new CountDownLatch(1);
    CountDownLatch commitPayment = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> payment =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        fineCommandService.recordPayment(
                            owner.getId(), group.getId(), member.getId(), 1000);
                        recorded.countDown();
                        try {
                          commitPayment.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(recorded.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 같은 그룹을 참조하는 회차·참석 행·CHARGE 를 저장한다
      Future<Long> charge = executor.submit(this::chargeAbsent);

      // then: 납부가 커밋하기 전에 끝난다
      assertThat(charge.get(5, TimeUnit.SECONDS)).isNotNull();
      commitPayment.countDown();
      payment.get(10, TimeUnit.SECONDS);
      assertThat(countOf("CHARGE")).isEqualTo(2);
    } finally {
      commitPayment.countDown();
      executor.shutdownNow();
    }
  }

  /** 다른 트랜잭션의 행 잠금을 기다리는 DB 세션이 생길 때까지 기다린다. */
  private void awaitBlockedSession() throws InterruptedException {
    for (int i = 0; i < 500; i++) {
      Long waiting =
          jdbcTemplate.queryForObject(
              "select count(*) from pg_stat_activity"
                  + " where datname = current_database() and wait_event_type = 'Lock'",
              Long.class);
      if (waiting != null && waiting > 0) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("잠금을 기다리는 세션이 생기지 않았습니다.");
  }
}
