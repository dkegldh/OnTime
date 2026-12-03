package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.group.service.GroupMemberService;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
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
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 빠지기 신청의 동시 요청. 앱의 검사를 여러 요청이 동시에 통과해도 DB 제약(부분 유니크 인덱스, FK)과 {@code @Version} 이 하나만
 * 반영되게 하는지 본다.
 *
 * <p>스레드마다 별도 트랜잭션이어야 경합이 재현되므로 클래스에 {@code @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서
 * 정리한다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class ExcuseRequestConcurrencyTest {

  private static final int THREADS = 10;

  @Autowired private ExcuseRequestService excuseRequestService;
  @Autowired private GroupMemberService groupMemberService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MutableClock clock;

  private Long ownerId;
  private Long guestId;
  private Long groupId;
  private Long meetingId;

  @BeforeEach
  void setUp() {
    // 서버 시각 2026-11-25T03:00Z. 약속 2026-12-31 19:00 KST 라 빠지기 마감(12-30T10:00Z) 한참 전이다.
    clock.setInstant(MutableClockConfig.NOW);
    User owner = userRepository.save(User.create("방장"));
    User guest = userRepository.save(User.create("손님"));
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
    groupMemberRepository.save(GroupMember.member(group, guest));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
    attendanceRepository.save(Attendance.ready(meeting, guest));
    ownerId = owner.getId();
    guestId = guest.getId();
    groupId = group.getId();
    meetingId = meeting.getId();
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  /** 작업들을 각자의 스레드에서 동시에 시작하고, 결과(성공 값 또는 예외)를 모은다. */
  private List<Object> runConcurrently(List<Callable<?>> tasks) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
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
    executor.shutdown();
    return results;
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

  private long requestCount() {
    return jdbcTemplate.queryForObject("select count(*) from excuse_requests", Long.class);
  }

  private String attendanceStatusOf(Long userId) {
    return jdbcTemplate.queryForObject(
        "select status from attendances where user_id = ? and meeting_id = ?",
        String.class,
        userId,
        meetingId);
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

  @Test
  @DisplayName("같은 멤버가 동시에 10번 신청하면 1번만 저장되고 나머지는 EXCUSE_ALREADY_REQUESTED다")
  void request_sameUserConcurrently_savedOnce() throws Exception {
    // given
    List<Callable<?>> tasks = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      tasks.add(() -> excuseRequestService.request(guestId, meetingId, null));
    }

    // when
    List<Object> results = runConcurrently(tasks);

    // then: 앱 검사를 같이 통과한 요청도 부분 유니크 인덱스 위반이 EXCUSE_ALREADY_REQUESTED 로 바뀐다
    Map<Object, Integer> counts = countByKind(results);
    assertThat(counts).containsOnlyKeys("OK", ErrorCode.EXCUSE_ALREADY_REQUESTED);
    assertThat(counts).containsEntry("OK", 1);
    assertThat(requestCount()).isEqualTo(1);
  }

  @RepeatedTest(5)
  @DisplayName("승인과 취소가 동시에 오면 하나만 반영되고, 신청과 참석 상태가 서로 맞는다 (승인됨+EXCUSED 또는 취소됨+READY)")
  void approveAndCancel_concurrently_onlyOneApplied() throws Exception {
    // given
    Long requestId = excuseRequestService.request(guestId, meetingId, null).id();

    // when
    List<Object> results =
        runConcurrently(
            List.of(
                () -> excuseRequestService.approve(ownerId, requestId),
                () -> {
                  excuseRequestService.cancel(guestId, meetingId);
                  return "canceled";
                }));

    // then: 진 쪽은 먼저 커밋된 결과를 보고 거절되거나(INVALID_STATE, 취소할 PENDING 없음) @Version 충돌로 실패한다
    Map<Object, Integer> counts = countByKind(results);
    assertThat(counts.keySet())
        .isSubsetOf(
            "OK",
            ErrorCode.INVALID_STATE,
            ErrorCode.EXCUSE_REQUEST_NOT_FOUND,
            ObjectOptimisticLockingFailureException.class);
    assertThat(counts).containsEntry("OK", 1);
    String requestStatus =
        jdbcTemplate.queryForObject(
            "select status from excuse_requests where id = ?", String.class, requestId);
    String attendanceStatus = attendanceStatusOf(guestId);
    assertThat(requestStatus + "/" + attendanceStatus).isIn("APPROVED/EXCUSED", "CANCELED/READY");
  }

  /**
   * 승인 트랜잭션이 신청을 PENDING으로 읽고 바꾼 뒤(아직 flush 전) 멈추게 하고, 그동안 {@code competitor} 가 같은 신청을 처리해
   * 커밋하게 한다. 이어서 승인 트랜잭션을 커밋하고 그 결과(예외 또는 null)를 돌려준다.
   */
  private Object approveAfterCompetitorCommits(Long requestId, Runnable competitor)
      throws Exception {
    CountDownLatch approved = new CountDownLatch(1);
    CountDownLatch commitApprove = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<Object> approve =
          executor.submit(
              () -> {
                try {
                  transactionTemplate.executeWithoutResult(
                      s -> {
                        excuseRequestService.approve(ownerId, requestId);
                        approved.countDown();
                        try {
                          commitApprove.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                      });
                  return null;
                } catch (Exception e) {
                  return e;
                }
              });
      // 전제: 승인이 예외 없이 상태를 바꾸고, 커밋 전에 멈춰 있다
      assertThat(approved.await(10, TimeUnit.SECONDS)).as("승인이 커밋 전 지점에 도달").isTrue();
      assertThat(approve.isDone()).as("승인 트랜잭션이 아직 끝나지 않음").isFalse();
      competitor.run();
      commitApprove.countDown();
      return approve.get(10, TimeUnit.SECONDS);
    } finally {
      commitApprove.countDown();
      executor.shutdownNow();
    }
  }

  private String requestStatusOf(Long requestId) {
    return jdbcTemplate.queryForObject(
        "select status from excuse_requests where id = ?", String.class, requestId);
  }

  @Test
  @DisplayName("승인이 PENDING을 읽은 뒤 취소가 먼저 커밋되면, 승인은 @Version 충돌로 실패하고 CANCELED/READY가 남는다")
  void approve_cancelCommitsAfterApproveLoaded_optimisticLockFailure() throws Exception {
    // given
    Long requestId = excuseRequestService.request(guestId, meetingId, null).id();

    // when
    Object result =
        approveAfterCompetitorCommits(
            requestId, () -> excuseRequestService.cancel(guestId, meetingId));

    // then: 앱 검사(PENDING)를 이미 통과한 승인도 버전이 바뀌어 커밋되지 않는다 (응답은 409 CONCURRENT_UPDATE)
    assertThat(result).isInstanceOf(ObjectOptimisticLockingFailureException.class);
    assertThat(requestStatusOf(requestId)).isEqualTo("CANCELED");
    assertThat(attendanceStatusOf(guestId)).isEqualTo("READY");
  }

  @Test
  @DisplayName("승인이 PENDING을 읽은 뒤 거절이 먼저 커밋되면, 승인은 @Version 충돌로 실패하고 REJECTED/READY가 남는다")
  void approve_rejectCommitsAfterApproveLoaded_optimisticLockFailure() throws Exception {
    // given
    Long requestId = excuseRequestService.request(guestId, meetingId, null).id();

    // when
    Object result =
        approveAfterCompetitorCommits(
            requestId, () -> excuseRequestService.reject(ownerId, requestId));

    // then
    assertThat(result).isInstanceOf(ObjectOptimisticLockingFailureException.class);
    assertThat(requestStatusOf(requestId)).isEqualTo("REJECTED");
    assertThat(attendanceStatusOf(guestId)).isEqualTo("READY");
  }

  @Test
  @DisplayName("승인이 PENDING을 읽은 뒤 신청자의 그룹 나가기가 먼저 커밋되면, 승인은 @Version 충돌(409 CONCURRENT_UPDATE)로 실패하고 신청과 참석 행이 남지 않는다")
  void approve_leaveCommitsAfterApproveLoaded_optimisticLockFailure() throws Exception {
    // given
    Long requestId = excuseRequestService.request(guestId, meetingId, null).id();

    // when: 나가기가 참석 행을 지우면 CASCADE 로 신청도 지워져, 승인의 UPDATE 가 0행이 된다
    Object result =
        approveAfterCompetitorCommits(requestId, () -> groupMemberService.leave(guestId, groupId));

    // then
    assertThat(result).isInstanceOf(ObjectOptimisticLockingFailureException.class);
    assertThat(requestCount()).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from attendances where user_id = ?", Long.class, guestId))
        .isZero();
  }

  @Test
  @DisplayName("신청 검사 뒤 그룹 나가기가 먼저 커밋되면, 신청 저장의 FK 위반이 NOT_GROUP_MEMBER로 바뀌고 신청은 남지 않는다")
  void request_leaveCommitsFirst_rejectedWithNotGroupMember() throws Exception {
    // given: 나가기 트랜잭션이 참석 행을 지우고 커밋 전에 멈춘다
    CountDownLatch leaveDeleted = new CountDownLatch(1);
    CountDownLatch commitLeave = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    Future<?> leave =
        executor.submit(
            () ->
                transactionTemplate.executeWithoutResult(
                    s -> {
                      groupMemberService.leave(guestId, groupId);
                      leaveDeleted.countDown();
                      try {
                        commitLeave.await(10, TimeUnit.SECONDS);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                    }));
    leaveDeleted.await(10, TimeUnit.SECONDS);

    // when: 신청은 아직 커밋되지 않은 나가기를 보지 못해 검사를 통과하고, 저장의 FK 검사에서 나가기를 기다린다
    Future<Object> request =
        executor.submit(
            () -> {
              try {
                return excuseRequestService.request(guestId, meetingId, null);
              } catch (Exception e) {
                return e;
              }
            });
    awaitBlockedSession();
    commitLeave.countDown();
    leave.get(10, TimeUnit.SECONDS);
    Object result = request.get(10, TimeUnit.SECONDS);
    executor.shutdown();

    // then
    assertThat(result)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_GROUP_MEMBER);
    assertThat(requestCount()).isZero();
  }

  @Test
  @DisplayName("신청 저장이 먼저면 그룹 나가기가 커밋을 기다렸다가 참석 행과 함께 신청까지 지운다")
  void leave_requestCommitsFirst_cascadesRequest() throws Exception {
    // given: 신청을 저장하고 커밋 전에 멈춘다
    CountDownLatch requested = new CountDownLatch(1);
    CountDownLatch commitRequest = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    Future<?> request =
        executor.submit(
            () ->
                transactionTemplate.executeWithoutResult(
                    s -> {
                      excuseRequestService.request(guestId, meetingId, null);
                      requested.countDown();
                      try {
                        commitRequest.await(10, TimeUnit.SECONDS);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                    }));
    requested.await(10, TimeUnit.SECONDS);

    // when: 나가기의 참석 행 삭제가 신청의 FK 잠금을 기다린다
    Future<?> leave = executor.submit(() -> groupMemberService.leave(guestId, groupId));
    awaitBlockedSession();
    commitRequest.countDown();
    request.get(10, TimeUnit.SECONDS);
    leave.get(10, TimeUnit.SECONDS);
    executor.shutdown();

    // then
    assertThat(requestCount()).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from attendances where user_id = ?", Long.class, guestId))
        .isZero();
  }
}
