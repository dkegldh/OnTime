package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.InviteCodeRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.ArriveRequest;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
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
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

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
  @Autowired private InviteCodeRepository inviteCodeRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private MutableClock clock;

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
    attendanceRepository.deleteAllInBatch();
    meetingRepository.deleteAllInBatch();
    inviteCodeRepository.deleteAllInBatch();
    groupMemberRepository.deleteAllInBatch();
    meetingGroupRepository.deleteAllInBatch();
    userRepository.deleteAllInBatch();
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

  /** 결과가 모두 성공(null)이거나 낙관적 락 충돌인지. 그 밖의 예외(INVALID_STATE 등)가 있으면 실패한다. */
  private static void assertOnlyOptimisticLockFailures(List<Exception> results) {
    for (Exception e : results) {
      assertThat(e == null || e instanceof ObjectOptimisticLockingFailureException)
          .as("예상하지 못한 실패: %s", e)
          .isTrue();
    }
  }

  private Attendance savedAttendance() {
    return attendanceRepository.findAll().get(0);
  }

  @RepeatedTest(5)
  @DisplayName("유예가 지난 뒤 도착과 스케줄러가 동시에 돌아도, 실패한 쪽을 다시 시도하면 LATE_ARRIVED로 끝나고 도착이 사라지지 않는다")
  void arriveAndScheduler_concurrently_noLostUpdate() throws Exception {
    // given: 유예가 지났고 결석 전, 약속 장소에서 도착
    clock.setInstant(AFTER_GRACE);
    ArriveRequest request = new ArriveRequest(37.4979, 127.0276);
    Callable<?> arrive = () -> meetingService.arrive(owner.getId(), meeting.getId(), request);
    Callable<?> schedule =
        () -> {
          attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);
          return null;
        };

    // when
    List<Exception> results = runConcurrently(List.of(arrive, schedule));

    // then: 실패는 낙관적 락 충돌뿐이다. (같이 READY를 읽으면 나중 커밋이 @Version 충돌로 실패)
    assertOnlyOptimisticLockFailures(results);
    // 실패한 쪽을 다시 시도한다. (도착은 사용자가 다시 누르고, 스케줄러는 다음 실행에서 다시 돈다)
    if (results.get(0) != null) {
      meetingService.arrive(owner.getId(), meeting.getId(), request);
    }
    if (results.get(1) != null) {
      attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);
    }
    Attendance saved = savedAttendance();
    assertThat(saved.getStatus()).isEqualTo(AttendanceStatus.LATE_ARRIVED);
    assertThat(saved.getArrivedAt()).isEqualTo(AFTER_GRACE);
    assertThat(meetingRepository.findById(meeting.getId()).orElseThrow().getStatus())
        .isEqualTo(MeetingStatus.ONGOING);
  }

  @Test
  @DisplayName("스케줄러 10개가 결석 시각에 같은 회차를 동시에 처리해도 참석 행은 한 번만 바뀌어 ABSENT, 회차는 CLOSED다")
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

    // then: 실패는 낙관적 락 충돌뿐이고, 적어도 하나는 성공한다.
    assertThat(results).contains((Exception) null);
    assertOnlyOptimisticLockFailures(results);
    Attendance saved = savedAttendance();
    assertThat(saved.getStatus()).isEqualTo(AttendanceStatus.ABSENT);
    // READY → LATE → ABSENT 를 한 트랜잭션에서 한 번 쓰므로 버전은 1. 두 번 반영됐다면 2 이상이다.
    assertThat(saved.getVersion()).isEqualTo(1L);
    assertThat(meetingRepository.findById(meeting.getId()).orElseThrow().getStatus())
        .isEqualTo(MeetingStatus.CLOSED);
  }
}
