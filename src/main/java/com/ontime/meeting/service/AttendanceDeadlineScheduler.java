package com.ontime.meeting.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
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
 * <p>여러 인스턴스가 떠 있어도 {@link #run} 은 ShedLock 잠금({@value #LOCK_NAME})을 얻은 인스턴스 하나만 실행하고, 나머지는
 * 그 분의 실행을 건너뛴다. 잠금은 중복 실행을 줄이는 앞단 방어다. 잠금이 풀린 채 실행이 겹쳐도(잠금 만료 뒤의 긴 실행 등)
 * 회차 행 비관적 락, 참석 행 {@code @Version}, 원장 부분 유니크 인덱스가 정합성을 지킨다. 잠금은 {@link #run} 에만 걸고
 * {@link #runAt} 에는 걸지 않는다.
 *
 * <p>{@code LockAssert.assertLocked()} 는 쓰지 않는다. 잠금 설정이 빠지면 매분 예외로 지각/결석 처리가 멈추는데, 잠금 없이
 * 실행해도 위의 DB 방어로 결과가 같으므로 멈추는 쪽이 더 나쁘다. 잠금이 실제로 걸리는지는 통합 테스트가 확인한다.
 *
 * <p>{@code ontime.scheduler.enabled=false} 면 등록하지 않는다. (통합 테스트는 꺼 두고 {@link #runAt} 이나 서비스를 직접
 * 호출한다) 실행 주기는 {@code ontime.scheduler.cron} 이고, {@code -} 면 등록은 하되 자동 실행하지 않는다.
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

  /** ShedLock 잠금 이름. {@code shedlock.name} 에 저장된다. */
  static final String LOCK_NAME = "attendanceDeadlineScheduler";

  /**
   * 잠금을 쥔 채 인스턴스가 죽어도 이 시간 뒤에는 풀린다. 매분 실행이므로 다음 분의 실행을 막지 않게 60초보다 짧게 둔다. 실행이
   * 이보다 길어 다음 분의 실행과 겹쳐도 DB 방어가 받친다.
   */
  static final String LOCK_AT_MOST_FOR = "55s";

  /**
   * 실행이 일찍 끝나도 이 시간까지는 잠금을 쥔다. 인스턴스 사이 시계 차이 때문에, 시계가 늦은 인스턴스가 같은 분의 실행을 잠금이
   * 풀린 뒤 다시 시작하는 것을 막는다. 다음 분의 실행은 막지 않게 60초보다 짧게 둔다.
   */
  static final String LOCK_AT_LEAST_FOR = "30s";

  private final AttendanceDeadlineService attendanceDeadlineService;
  private final Clock clock;

  @Scheduled(cron = "${ontime.scheduler.cron:0 * * * * *}")
  @SchedulerLock(
      name = LOCK_NAME,
      lockAtMostFor = LOCK_AT_MOST_FOR,
      lockAtLeastFor = LOCK_AT_LEAST_FOR)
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
