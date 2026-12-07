package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedger;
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
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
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
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 도착 버튼과 지각/결석 스케줄러, 또는 여러 스케줄러 인스턴스가 같은 참석 행을 동시에 바꿀 때 한쪽 변경이 사라지지 않는지 본다.
 *
 * <p>스레드마다 별도 트랜잭션이어야 경합이 재현되므로 클래스에 {@code @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서
 * 정리한다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class AttendanceDeadlineConcurrencyTest {

  private static final int THREADS = 10;

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분. (기대값은 손으로 계산한 상수)
  private static final Instant AFTER_GRACE = Instant.parse("2026-12-31T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");

  @Autowired private MeetingService meetingService;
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
  @Autowired private EntityManager entityManager;

  private User owner;
  private Meeting meeting;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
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
    groupMemberRepository.save(GroupMember.owner(group, owner));
    meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
  }

  @AfterEach
  void tearDown() {
    // 스케줄러가 원장(append-only) 행을 만들므로 전체 테이블을 비운다.
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  /** 작업들을 동시에 시작하고, 작업 순서대로 결과(성공이면 null, 실패면 예외)를 모은다. */
  private List<Exception> runConcurrently(List<Callable<?>> tasks) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
    CountDownLatch ready = new CountDownLatch(tasks.size());
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Exception>> futures = new ArrayList<>();
    for (Callable<?> task : tasks) {
      futures.add(
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                try {
                  task.call();
                  return null;
                } catch (Exception e) {
                  return e;
                }
              }));
    }
    ready.await();
    start.countDown();
    List<Exception> results = new CopyOnWriteArrayList<>();
    for (Future<Exception> future : futures) {
      results.add(future.get(30, TimeUnit.SECONDS));
    }
    executor.shutdown();
    return results;
  }

  private Attendance savedAttendanceOf(User user) {
    return attendanceRepository
        .findWithUserByMeetingIdAndUserId(meeting.getId(), user.getId())
        .orElseThrow();
  }

  private Attendance savedAttendance() {
    return attendanceRepository.findAll().get(0);
  }

  /**
   * {@code first} 를 트랜잭션 안에서 실행하고 커밋하기 직전에 멈춘다. 그 사이 {@code second} 를 별도 트랜잭션으로 실행해
   * 커밋한 뒤 {@code first} 를 커밋시킨다. 두 트랜잭션이 같은 행을 같은 버전으로 읽은 상황을 순서대로 재현한다.
   *
   * @return {@code first} 의 커밋 결과 (성공이면 null, 실패면 예외)
   */
  private Exception runFirstCommitLast(Runnable first, Runnable second) throws Exception {
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    CountDownLatch firstDone = new CountDownLatch(1);
    CountDownLatch commitFirst = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    Future<Exception> firstResult =
        executor.submit(
            () -> {
              try {
                tx.executeWithoutResult(
                    status -> {
                      first.run();
                      firstDone.countDown();
                      await(commitFirst);
                    });
                return null;
              } catch (Exception e) {
                return e;
              } finally {
                firstDone.countDown();
              }
            });
    assertThat(firstDone.await(30, TimeUnit.SECONDS)).isTrue();
    second.run();
    commitFirst.countDown();
    Exception result = firstResult.get(30, TimeUnit.SECONDS);
    executor.shutdown();
    return result;
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private List<FineLedger> ledgers() {
    return fineLedgerRepository.findByMeetingId(meeting.getId());
  }

  private MeetingStatus meetingStatus() {
    return meetingRepository.findById(meeting.getId()).orElseThrow().getStatus();
  }

  @Test
  @DisplayName("도착이 READY를 읽은 뒤 스케줄러가 먼저 LATE로 커밋하면, 도착 커밋은 낙관적 락으로 실패하고 다시 누르면 LATE_ARRIVED다")
  void arriveReadBeforeSchedulerCommit_arriveFailsThenRetrySucceeds() throws Exception {
    // given: 유예가 지났고 결석 전, 약속 장소에서 도착
    clock.setInstant(AFTER_GRACE);
    ArriveRequest request = new ArriveRequest(37.4979, 127.0276);

    // when: 도착 트랜잭션이 READY(v0)를 읽고 바꾼 채 멈춘 사이 스케줄러가 LATE(v1)로 커밋
    Exception arriveResult =
        runFirstCommitLast(
            () -> meetingService.arrive(owner.getId(), meeting.getId(), request),
            () -> attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE));

    // then: @Version 이 없으면 도착이 LATE를 덮어써 성공한다. 예외 핸들러는 하위 타입
    // ObjectOptimisticLockingFailureException 만 409 CONCURRENT_UPDATE 로 바꾸므로 하위 타입까지 본다.
    // (스케줄러 쪽은 응답이 없다. AttendanceDeadlineScheduler 는 회차 처리 실패를 모두 회차 단위로 넘기고 다음 실행에서
    // 다시 처리하되, 부모 타입 OptimisticLockingFailureException 이면 예상된 충돌로 보고 info 로그만 남기므로 부모 타입까지 본다)
    assertThat(arriveResult).isInstanceOf(ObjectOptimisticLockingFailureException.class);
    assertThat(savedAttendance().getStatus()).isEqualTo(AttendanceStatus.LATE);
    // 사용자가 다시 누르면 LATE → LATE_ARRIVED
    meetingService.arrive(owner.getId(), meeting.getId(), request);
    Attendance saved = savedAttendance();
    assertThat(saved.getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);
    assertThat(saved.getArrivedAt()).isEqualTo(AFTER_GRACE);
    // LATE 인 동안에는 부과하지 않았고, 다음 실행에서 지각비 1건이 부과된다
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE.plusSeconds(60));
    assertThat(ledgers())
        .extracting(FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(ChargeReason.LATE, 3000L));
  }

  @Test
  @DisplayName("스케줄러가 READY를 읽은 뒤 도착이 먼저 커밋하면, 스케줄러 회차 처리는 롤백되고 LATE_ARRIVED가 남는다 (변경 유실 없음)")
  void schedulerReadBeforeArriveCommit_schedulerRollsBackAndArrivalKept() throws Exception {
    // given
    clock.setInstant(AFTER_GRACE);
    ArriveRequest request = new ArriveRequest(37.4979, 127.0276);

    // when: 스케줄러 트랜잭션이 READY(v0)를 LATE로 바꾼 채 멈춘 사이 도착이 LATE_ARRIVED(v1)로 커밋
    Exception schedulerResult =
        runFirstCommitLast(
            () -> attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE),
            () -> meetingService.arrive(owner.getId(), meeting.getId(), request));

    // then: @Version 이 없으면 스케줄러가 LATE_ARRIVED를 LATE로 덮어쓴다
    assertThat(schedulerResult).isInstanceOf(OptimisticLockingFailureException.class);
    Attendance saved = savedAttendance();
    assertThat(saved.getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);
    assertThat(saved.getArrivedAt()).isEqualTo(AFTER_GRACE);
    // 회차 시작도 같은 트랜잭션이라 함께 롤백되고, 다음 실행에서 처리된다
    assertThat(meetingStatus()).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(ledgers()).isEmpty();
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);
    assertThat(meetingStatus()).isEqualTo(MeetingStatus.ONGOING);
    assertThat(savedAttendance().getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);
    // 다음 실행에서 지각 도착에 지각비 1건이 부과된다
    assertThat(ledgers())
        .extracting(FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(ChargeReason.LATE, 3000L));
  }

  @Test
  @DisplayName("스케줄러가 다른 멤버에게 지각비를 부과하는 중에도 방장 행의 LATE UPDATE를 커밋 전에 보내지 않아, 방장의 도착 요청이 기다리지 않는다")
  void schedulerChargingWhileArrive_noMidTransactionFlush() throws Exception {
    // given: 이미 지각 도착한 멤버(부과 대상, 부과 조회가 실제로 돈다)와, 아직 READY인 방장
    User lateMember = userRepository.save(User.create("지각 멤버"));
    groupMemberRepository.save(GroupMember.member(meeting.getGroup(), lateMember));
    Attendance lateArrived = Attendance.ready(meeting, lateMember);
    lateArrived.arrive(Instant.parse("2026-12-31T10:06:00Z"), 37.4979, 127.0276);
    attendanceRepository.save(lateArrived);
    clock.setInstant(AFTER_GRACE);
    ArriveRequest request = new ArriveRequest(37.4979, 127.0276);

    // when: 스케줄러가 방장을 LATE로 바꾸고 지각 멤버에 부과한 채 커밋 전에 멈춘 사이 방장이 도착한다.
    // 부과 조회가 AUTO flush 로 방장 행 UPDATE 를 먼저 보내면, 도착 커밋이 그 행 잠금을 기다려 여기서 멈춘다.
    Exception schedulerResult =
        runFirstCommitLast(
            () -> attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE),
            () -> meetingService.arrive(owner.getId(), meeting.getId(), request));

    // then: 도착이 먼저 커밋되고, 스케줄러는 방장 행의 @Version 충돌로 부과까지 롤백된다
    assertThat(schedulerResult).isInstanceOf(OptimisticLockingFailureException.class);
    assertThat(ledgers()).isEmpty();
    // 다음 실행에서 두 지각 도착 모두 지각비가 부과된다
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE.plusSeconds(60));
    assertThat(ledgers())
        .extracting(l -> l.getAttendance().getId(), FineLedger::getReason)
        .containsExactlyInAnyOrder(
            tuple(lateArrived.getId(), ChargeReason.LATE),
            tuple(savedAttendanceOf(owner).getId(), ChargeReason.LATE));
  }

  @Test
  @DisplayName("결석 시각에 스케줄러가 READY를 결석으로 부과한 뒤, 결석 1초 전 도착이 먼저 커밋하면 결석비도 함께 롤백되고 다음 실행에서 지각비만 부과된다")
  void schedulerAtAbsentReadBeforeArriveCommit_chargeRolledBackThenLateCharged() throws Exception {
    // given: 방장이 결석 1초 전(10:59:59)에 도착한다
    clock.setInstant(ABSENT_FROM.minusSeconds(1));
    ArriveRequest request = new ArriveRequest(37.4979, 127.0276);

    // when: 스케줄러가 방장을 READY(v0)로 읽어 ABSENT로 바꾸고 결석비 6,000원을 INSERT 한 채 멈춘 사이 도착이 커밋된다
    Exception schedulerResult =
        runFirstCommitLast(
            () -> attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM),
            () -> meetingService.arrive(owner.getId(), meeting.getId(), request));

    // then: 부과가 같은 트랜잭션이라 전이와 함께 롤백된다. (따로 커밋되면 잘못된 결석비가 남고,
    // 중복 방지 때문에 올바른 지각비를 영영 매길 수 없다)
    assertThat(schedulerResult).isInstanceOf(OptimisticLockingFailureException.class);
    assertThat(ledgers()).isEmpty();
    assertThat(meetingStatus()).isEqualTo(MeetingStatus.SCHEDULED);
    assertThat(savedAttendance().getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);

    // when: 다음 실행
    attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM.plusSeconds(60));

    // then
    assertThat(meetingStatus()).isEqualTo(MeetingStatus.CLOSED);
    assertThat(ledgers())
        .extracting(FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(ChargeReason.LATE, 3000L));
  }

  @Test
  @DisplayName("한 인스턴스가 회차를 닫는 중에 이전 시각을 든 다른 인스턴스가 같은 회차를 처리해도 CLOSED가 ONGOING으로 되돌아가지 않는다")
  void staleSchedulerWhileClosing_meetingStaysClosed() throws Exception {
    // given: 참석 행이 모두 끝나 있어(정시 도착) 두 처리가 쓰는 행은 meetings 뿐이다
    clock.setInstant(Instant.parse("2026-12-31T09:58:00Z"));
    meetingService.arrive(owner.getId(), meeting.getId(), new ArriveRequest(37.4979, 127.0276));
    Instant staleNow = Instant.parse("2026-12-31T10:05:00Z");

    // when: 결석 시각으로 닫는 트랜잭션이 커밋 직전에 멈춘 사이, 유예 끝 시각을 든 처리가 같은 회차를 처리한다.
    ExecutorService stale = Executors.newSingleThreadExecutor();
    List<Future<?>> staleRun = new ArrayList<>();
    Exception closeResult =
        runFirstCommitLast(
            () -> {
              attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);
              // CLOSED UPDATE 를 DB에 보내 둔다(커밋 직전 상태). 잠금이 없으면 늦은 처리는 SCHEDULED를 읽고,
              // 자기 UPDATE 가 이 행 잠금을 기다렸다가 CLOSED 커밋 뒤에 ONGOING으로 덮어쓴다.
              entityManager.flush();
            },
            () -> {
              staleRun.add(
                  stale.submit(() -> attendanceDeadlineService.process(meeting.getId(), staleNow)));
              try {
                // 늦은 처리가 회차를 읽으러 들어갈 시간을 준다. (잠금이 있으면 여기서 기다린다)
                Thread.sleep(500);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    staleRun.get(0).get(30, TimeUnit.SECONDS);
    stale.shutdown();

    // then
    assertThat(closeResult).isNull();
    assertThat(meetingStatus()).isEqualTo(MeetingStatus.CLOSED);
  }

  @Test
  @DisplayName("스케줄러 10개가 결석 시각에 같은 회차를 동시에 처리해도 모두 충돌 없이 끝나고, 참석 행은 한 번만 바뀌어 ABSENT, 결석비 1건, 회차는 CLOSED다")
  void schedulers_concurrently_appliedOnce() throws Exception {
    // given
    List<Callable<?>> tasks = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      tasks.add(
          () -> {
            attendanceDeadlineService.process(meeting.getId(), ABSENT_FROM);
            return null;
          });
    }

    // when
    List<Exception> results = runConcurrently(tasks);

    // then: 회차를 잠가 읽으므로 처리가 하나씩 진행되고, 뒤에 들어온 쪽은 CLOSED를 보고 아무것도 하지 않는다.
    // 그래서 낙관적 락 충돌도 없이 모두 성공한다. (잠금이 빠지면 같이 READY를 읽은 쪽이 충돌로 실패한다)
    assertThat(results).containsOnlyNulls();
    Attendance saved = savedAttendance();
    assertThat(saved.getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    // READY → LATE → ABSENT 를 한 트랜잭션에서 한 번 쓰므로 버전은 1. 두 번 반영됐다면 2 이상이다.
    assertThat(saved.getVersion()).isEqualTo(1L);
    assertThat(meetingStatus()).isEqualTo(MeetingStatus.CLOSED);
    // 결석비도 한 번만 부과된다
    assertThat(ledgers())
        .extracting(FineLedger::getReason, FineLedger::getAmount)
        .containsExactly(tuple(ChargeReason.ABSENT, 6000L));
  }
}
