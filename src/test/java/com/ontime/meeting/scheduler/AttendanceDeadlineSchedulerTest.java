package com.ontime.meeting.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

import com.ontime.meeting.service.AttendanceDeadlineService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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

  @Test
  @DisplayName("한 번의 실행은 시작할 때 구한 서버 시각 하나로 모든 회차를 처리한다")
  void run_usesSingleServerInstantForAllMeetings() {
    // given
    given(attendanceDeadlineService.findMeetingIdsToProcess(NOW)).willReturn(List.of(1L, 2L));

    // when
    scheduler().run();

    // then
    verify(attendanceDeadlineService).process(1L, NOW);
    verify(attendanceDeadlineService).process(2L, NOW);
  }
}
