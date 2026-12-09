package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;

import com.ontime.TestcontainersConfiguration;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClockConfig;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 지각/결석 스케줄러의 ShedLock 잠금을 실제 PostgreSQL 과 Spring 프록시로 검증한다.
 *
 * <p>스케줄러 빈을 켜되({@code enabled=true}) cron 을 {@code -} 로 두어 자동 실행은 막고, 프록시가 붙은 {@link
 * AttendanceDeadlineScheduler#run} 을 직접 부른다. 회차 처리 결과는 다른 테스트가 보므로, 여기서는 서비스를 mock 으로 두고
 * "처리를 시작한 횟수"({@code findMeetingIdsToProcess} 호출 수)로 실행 여부를 본다.
 */
@SpringBootTest(properties = {"ontime.scheduler.enabled=true", "ontime.scheduler.cron=-"})
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class AttendanceDeadlineSchedulerLockTest {

  /** time zone 테스트용 잠금 설정의 생성 시각. usingDbTime 은 DB 시계를 쓰므로 값 자체는 판정에 쓰이지 않는다. */
  private static final Instant LOCK_CREATED_AT = Instant.parse("2026-12-31T10:00:00Z");

  /**
   * 운영 잠금 이름. {@link AttendanceDeadlineScheduler#LOCK_NAME} 을 참조하지 않고 손으로 적는다. 이름이 바뀌면 배포 중 이전
   * 버전과 새 버전 인스턴스가 서로 다른 잠금을 잡아 함께 실행하므로, 바뀌면 테스트가 실패해야 한다.
   */
  private static final String LOCK_NAME = "attendanceDeadlineScheduler";

  private static final String HELD_SECONDS_SQL =
      "select extract(epoch from lock_until - locked_at) from shedlock where name = ?";

  @Autowired private AttendanceDeadlineScheduler scheduler;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private DataSource dataSource;

  @MockitoBean private AttendanceDeadlineService attendanceDeadlineService;

  private final AtomicInteger runsStarted = new AtomicInteger();

  @BeforeEach
  void setUp() {
    given(attendanceDeadlineService.findMeetingIdsToProcess(any()))
        .willAnswer(
            invocation -> {
              runsStarted.incrementAndGet();
              return List.of();
            });
  }

  /**
   * 잠금 행은 지우지 않고 만료시킨다. ShedLock 은 만든 잠금 행을 기억하고 UPDATE 만 하므로, 지우면 이 컨텍스트의 다음 테스트가
   * 잠금을 얻지 못할 수 있다. ({@link DatabaseCleaner} 도 {@code shedlock} 은 비우지 않는다)
   */
  @AfterEach
  void tearDown() {
    expireAllLocks();
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  @Test
  @DisplayName("두 인스턴스가 동시에 run()을 부르면 잠금을 얻은 한쪽만 실행하고, 다른 쪽은 기다리지 않고 건너뛴다")
  void run_concurrentCalls_onlyLockHolderRuns() throws Exception {
    // given: 먼저 시작한 실행이 처리 도중에 멈춰 잠금을 쥐고 있게 한다.
    CountDownLatch firstRunEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstRun = new CountDownLatch(1);
    // given(mock.메서드()) 로 다시 스텁하면 setUp 의 answer 가 한 번 실행되어 횟수가 늘어나므로, 부르지 않는 형태로 스텁한다.
    willAnswer(
            invocation -> {
              runsStarted.incrementAndGet();
              firstRunEntered.countDown();
              releaseFirstRun.await(10, TimeUnit.SECONDS);
              return List.of();
            })
        .given(attendanceDeadlineService)
        .findMeetingIdsToProcess(any());
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> first = executor.submit(scheduler::run);
      assertThat(firstRunEntered.await(10, TimeUnit.SECONDS)).isTrue();

      // when: 잠금이 잡힌 동안 다른 인스턴스가 실행한다.
      Future<?> second = executor.submit(scheduler::run);
      second.get(10, TimeUnit.SECONDS);

      // then: 두 번째 실행은 처리를 시작하지 않고 끝났다. (첫 실행은 아직 멈춰 있음)
      assertThat(runsStarted).hasValue(1);
      assertThat(first.isDone()).isFalse();
    } finally {
      releaseFirstRun.countDown();
      executor.shutdown();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
    assertThat(runsStarted).hasValue(1);
  }

  @Test
  @DisplayName("실행 중에는 잠금이 locked_at + 55초(lockAtMostFor)까지 잡혀 있어, 잠금을 쥔 인스턴스가 죽어도 다음 분의 실행을 막지 않는다")
  void run_whileRunning_lockHeldForLockAtMostFor() throws Exception {
    // given: 실행이 처리 도중에 멈춰 잠금을 쥐고 있게 한다.
    CountDownLatch runEntered = new CountDownLatch(1);
    CountDownLatch releaseRun = new CountDownLatch(1);
    willAnswer(
            invocation -> {
              runsStarted.incrementAndGet();
              runEntered.countDown();
              releaseRun.await(10, TimeUnit.SECONDS);
              return List.of();
            })
        .given(attendanceDeadlineService)
        .findMeetingIdsToProcess(any());
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      executor.submit(scheduler::run);
      assertThat(runEntered.await(10, TimeUnit.SECONDS)).isTrue();

      // when
      Double heldSeconds = jdbcTemplate.queryForObject(HELD_SECONDS_SQL, Double.class, LOCK_NAME);

      // then
      assertThat(heldSeconds).isEqualTo(55.0);
    } finally {
      releaseRun.countDown();
      executor.shutdown();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  @DisplayName("실행이 일찍 끝나도 잠금은 locked_at + 30초(lockAtLeastFor)까지 남는다")
  void run_finishedEarly_lockUntilIsLockedAtPlusLockAtLeastFor() {
    // when
    scheduler.run();

    // then
    Double heldSeconds = jdbcTemplate.queryForObject(HELD_SECONDS_SQL, Double.class, LOCK_NAME);
    assertThat(heldSeconds).isEqualTo(30.0);
  }

  @Test
  @DisplayName("lockAtLeastFor 안에 다시 부른 run()은 실행하지 않는다 (시계가 늦은 인스턴스의 같은 분 재실행 방지)")
  void run_withinLockAtLeastFor_skipped() {
    // given
    scheduler.run();

    // when
    scheduler.run();

    // then
    assertThat(runsStarted).hasValue(1);
  }

  @Test
  @DisplayName("잠금이 만료된 뒤의 run()은 다시 실행한다")
  void run_afterLockExpired_runsAgain() {
    // given
    scheduler.run();
    expireAllLocks();

    // when
    scheduler.run();

    // then
    assertThat(runsStarted).hasValue(2);
  }

  @Test
  @DisplayName("runAt()에는 잠금이 없어, run()의 잠금이 남아 있어도 실행한다")
  void runAt_whileRunLockHeld_stillRuns() {
    // given: run() 의 잠금이 lockAtLeastFor 동안 남아 있다.
    scheduler.run();

    // when: 프록시가 붙은 빈에서 runAt 을 부른다.
    scheduler.runAt(LOCK_CREATED_AT);

    // then
    assertThat(runsStarted).hasValue(2);
  }

  @Test
  @DisplayName("앱 서버 시계가 어긋나도 잠금 시각은 DB 시계(usingDbTime)로 기록된다")
  void run_appServerClockSkewed_lockTimesFollowDbClock() {
    // given: ShedLock 이 쓰는 앱 서버 시계를 1시간 앞으로 어긋나게 한다. usingDbTime 이 빠지면 이 시계로 기록된다.
    ClockProvider.setClock(Clock.offset(Clock.systemUTC(), Duration.ofHours(1)));
    try {
      // when
      scheduler.run();
    } finally {
      // ShedLock 의 기본 시계로 되돌린다. (static 상태. 테스트는 병렬로 돌지 않음)
      ClockProvider.setClock(Clock.systemUTC());
    }

    // then
    Double lagSeconds =
        jdbcTemplate.queryForObject(
            "select extract(epoch from timezone('utc', now()) - locked_at)"
                + " from shedlock where name = ?",
            Double.class,
            LOCK_NAME);
    assertThat(lagSeconds).isBetween(0.0, 10.0);
  }

  @Test
  @DisplayName("세션 time zone이 Asia/Seoul인 인스턴스가 잡은 잠금을 UTC 세션 인스턴스가 가져가지 못한다 (TIMESTAMP 컬럼)")
  void lock_heldBySeoulSession_notAcquirableByUtcSession() throws SQLException {
    Connection seoul = dataSource.getConnection();
    Connection utc = dataSource.getConnection();
    try {
      // given
      setTimeZone(seoul, "Asia/Seoul");
      setTimeZone(utc, "UTC");
      LockConfiguration config =
          new LockConfiguration(
              LOCK_CREATED_AT, "timezone-test", Duration.ofSeconds(55), Duration.ZERO);
      Optional<SimpleLock> seoulLock = lockProviderOn(seoul).lock(config);
      assertThat(seoulLock).isPresent();

      // when
      Optional<SimpleLock> utcLock = lockProviderOn(utc).lock(config);

      // then: TIMESTAMPTZ 컬럼이었다면 서울 세션이 쓴 잠금 시각이 9시간 이른 시각으로 해석되어 이미 만료된 잠금이 된다.
      assertThat(utcLock).isEmpty();
      seoulLock.get().unlock();
    } finally {
      // 풀 커넥션이므로 세션 time zone 을 되돌린 뒤 돌려준다.
      resetTimeZoneAndClose(seoul);
      resetTimeZoneAndClose(utc);
    }
  }

  private void expireAllLocks() {
    jdbcTemplate.update(
        "update shedlock set lock_until = timezone('utc', now()) - interval '1 second'");
  }

  private static void setTimeZone(Connection connection, String timeZone) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute("set time zone '" + timeZone + "'");
    }
  }

  private static void resetTimeZoneAndClose(Connection connection) throws SQLException {
    try (connection;
        Statement statement = connection.createStatement()) {
      statement.execute("reset time zone");
    }
  }

  /**
   * 주어진 커넥션 하나만 쓰는 잠금 제공자. 세션 time zone 을 인스턴스마다 다르게 두려고 운영 빈 대신 만든다. 설정은 운영
   * ({@code SchedulingConfig})과 같은 {@code usingDbTime} 이고, 운영 빈이 DB 시계를 쓰는지는 위의 시계 어긋남 테스트가 본다.
   */
  private static LockProvider lockProviderOn(Connection connection) {
    return new JdbcTemplateLockProvider(
        JdbcTemplateLockProvider.Configuration.builder()
            .withJdbcTemplate(new JdbcTemplate(new SingleConnectionDataSource(connection, true)))
            .usingDbTime()
            .build());
  }
}
