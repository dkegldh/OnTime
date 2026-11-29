package com.ontime.meeting.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 지각/결석 처리 스케줄러. 매분 0초에 돈다.
 *
 * <p>한 번의 실행은 시작할 때 구한 서버 시각 하나로 모든 회차를 판정한다. 회차마다 트랜잭션을 나누므로 한 회차의 실패(낙관적 락
 * 충돌 등)는 다른 회차를 막지 않고, 실패한 회차는 상태가 그대로라 다음 실행에서 다시 처리된다.
 *
 * <p>{@code ontime.scheduler.enabled=false} 면 등록하지 않는다. (통합 테스트는 꺼 두고 {@link #runAt} 이나 서비스를 직접
 * 호출한다)
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "ontime.scheduler",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public class AttendanceDeadlineScheduler {

  private final AttendanceDeadlineService attendanceDeadlineService;
  private final Clock clock;

  @Scheduled(cron = "0 * * * * *")
  public void run() {
    runAt(Instant.now(clock));
  }

  /** 서버 시각 {@code now} 기준으로 처리 대상 회차를 하나씩 처리하고, 실패한 회차 수를 돌려준다. */
  public int runAt(Instant now) {
    List<Long> meetingIds = attendanceDeadlineService.findMeetingIdsToProcess(now);
    int failed = 0;
    for (Long meetingId : meetingIds) {
      try {
        attendanceDeadlineService.process(meetingId, now);
      } catch (OptimisticLockingFailureException e) {
        // 도착 버튼과 같은 참석 행을 동시에 바꾼 경우. 설계상 예상된 충돌이라 한 줄만 남긴다.
        failed++;
        log.info("지각/결석 처리 중 동시 변경 충돌, 다음 실행에서 다시 처리합니다. meetingId={}", meetingId);
      } catch (RuntimeException e) {
        failed++;
        log.warn("지각/결석 처리 실패, 다음 실행에서 다시 처리합니다. meetingId={}", meetingId, e);
      }
    }
    if (failed > 0) {
      log.warn("지각/결석 처리: 대상 {}개 중 {}개 실패 (now={})", meetingIds.size(), failed, now);
    }
    return failed;
  }
}
