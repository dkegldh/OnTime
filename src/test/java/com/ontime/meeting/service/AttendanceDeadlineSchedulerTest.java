package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

@ExtendWith(MockitoExtension.class)
class AttendanceDeadlineSchedulerTest {

  private static final Instant NOW = Instant.parse("2026-12-31T10:05:00Z");

  @Mock private AttendanceDeadlineService attendanceDeadlineService;

  private AttendanceDeadlineScheduler scheduler() {
    return new AttendanceDeadlineScheduler(
        attendanceDeadlineService, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("한 회차 처리가 실패해도 다음 회차를 처리하고, 실패한 회차 수를 돌려준다")
  void runAt_oneMeetingFails_othersStillProcessed() {
    // given
    given(attendanceDeadlineService.findMeetingIdsToProcess(NOW)).willReturn(List.of(1L, 2L, 3L));
    // 다른 회차 id 로도 호출되므로 strict stubbing 의 인자 불일치 경고를 끈다.
    lenient()
        .doThrow(new ObjectOptimisticLockingFailureException("Attendance", 10L))
        .when(attendanceDeadlineService)
        .process(2L, NOW);

    // when
    int failed = scheduler().runAt(NOW);

    // then
    assertThat(failed).isEqualTo(1);
    verify(attendanceDeadlineService).process(1L, NOW);
    verify(attendanceDeadlineService).process(3L, NOW);
  }

  /** instant() 를 부를 때마다 1초씩 나아가는 Clock. 실행 중에 시각을 다시 구하면 다른 값이 나온다. */
  private static final class AdvancingClock extends Clock {
    private Instant next;

    AdvancingClock(Instant start) {
      this.next = start;
    }

    @Override
    public Instant instant() {
      Instant current = next;
      next = next.plusSeconds(1);
      return current;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }
  }

  @Test
  @DisplayName("실행 중에 시계가 나아가도 모든 회차를 실행 시작 시각 하나로 처리한다")
  void run_clockAdvancesDuringRun_allMeetingsUseStartInstant() {
    // given
    AttendanceDeadlineScheduler scheduler =
        new AttendanceDeadlineScheduler(attendanceDeadlineService, new AdvancingClock(NOW));
    given(attendanceDeadlineService.findMeetingIdsToProcess(NOW)).willReturn(List.of(1L, 2L, 3L));

    // when
    scheduler.run();

    // then
    verify(attendanceDeadlineService).process(1L, NOW);
    verify(attendanceDeadlineService).process(2L, NOW);
    verify(attendanceDeadlineService).process(3L, NOW);
  }

  // ---- 등록 조건 (ontime.scheduler.enabled) ----

  private static ApplicationContextRunner contextRunner() {
    return new ApplicationContextRunner()
        .withBean(AttendanceDeadlineService.class, () -> mock(AttendanceDeadlineService.class))
        .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
        .withUserConfiguration(AttendanceDeadlineScheduler.class);
  }

  @Test
  @DisplayName("ontime.scheduler.enabled 가 없으면 스케줄러를 등록한다 (운영 기본값)")
  void registration_propertyMissing_registered() {
    contextRunner()
        .run(context -> assertThat(context).hasSingleBean(AttendanceDeadlineScheduler.class));
  }

  @Test
  @DisplayName("ontime.scheduler.enabled=true 면 스케줄러를 등록한다")
  void registration_enabledTrue_registered() {
    contextRunner()
        .withPropertyValues("ontime.scheduler.enabled=true")
        .run(context -> assertThat(context).hasSingleBean(AttendanceDeadlineScheduler.class));
  }

  @Test
  @DisplayName("ontime.scheduler.cron 이 없으면 매분 0초에 실행하도록 등록한다 (운영 기본값)")
  void schedule_cronPropertyMissing_everyMinuteAtSecondZero() {
    contextRunner()
        .withUserConfiguration(SchedulingEnabled.class)
        .run(
            context -> {
              List<String> crons =
                  context.getBean(ScheduledTaskHolder.class).getScheduledTasks().stream()
                      .map(ScheduledTask::getTask)
                      .filter(CronTask.class::isInstance)
                      .map(task -> ((CronTask) task).getExpression())
                      .toList();
              assertThat(crons).containsExactly("0 * * * * *");
            });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableScheduling
  static class SchedulingEnabled {}

  @Test
  @DisplayName("ontime.scheduler.enabled=false 면 스케줄러를 등록하지 않는다")
  void registration_enabledFalse_notRegistered() {
    contextRunner()
        .withPropertyValues("ontime.scheduler.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(AttendanceDeadlineScheduler.class));
  }
}
