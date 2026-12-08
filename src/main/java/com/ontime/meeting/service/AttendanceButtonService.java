package com.ontime.meeting.service;

import com.ontime.meeting.dto.ArriveRequest;
import com.ontime.meeting.dto.AttendanceResponse;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;

/**
 * 출발/도착 버튼의 진입점. 같은 참석 행을 다른 요청(지각/결석 스케줄러, 같은 사용자의 중복 클릭)이 먼저 바꿔 {@code @Version}
 * 충돌이 나면, 새 트랜잭션으로 한 번만 다시 판정한다.
 *
 * <p>충돌한 시도는 아무것도 저장되지 않았으므로 다시 실행해도 중복 반영이 없다. 다시 판정은 {@link MeetingService} 의 규칙과
 * 서버 시각을 그대로 쓰므로, 결과는 그 시점에 처음 누른 것과 같다. 스케줄러가 LATE로 바꾼 뒤의 도착은 바로 LATE_ARRIVED가
 * 되고, 결석 시각이나 유예 끝 경계에서 진 출발/도착은 경계 뒤에 누른 것과 같은 {@code INVALID_STATE} 가 된다. 충돌을 그대로
 * 409 "다시 시도해 주세요"로 돌려주면 이 경계 경우에는 다시 눌러도 거절되어 안내가 틀린다.
 *
 * <p>다시 판정도 충돌하면 그대로 던져 {@code 409 CONCURRENT_UPDATE} 가 된다. (스케줄러는 회차마다 1분에 한 번 돌아 연속 충돌은
 * 드물고, 무한 재시도를 막으려고 1회로 제한한다)
 *
 * <p>클래스에 {@code @Transactional} 을 붙이지 않는다. 충돌은 커밋 때 나므로 이 클래스가 트랜잭션을 열면 재시도가 이미 롤백
 * 표시된 같은 트랜잭션 안에서 돌아 의미가 없다. 트랜잭션은 호출하는 {@link MeetingService} 메서드마다 따로 열린다.
 */
@Service
@RequiredArgsConstructor
public class AttendanceButtonService {

  private final MeetingService meetingService;

  /** 출발. 규칙과 에러는 {@link MeetingService#depart} 와 같고, 충돌하면 한 번 다시 판정한다. */
  public AttendanceResponse depart(Long userId, Long meetingId) {
    return retryOnceOnConflict(() -> meetingService.depart(userId, meetingId));
  }

  /** 도착. 규칙과 에러는 {@link MeetingService#arrive} 와 같고, 충돌하면 한 번 다시 판정한다. */
  public AttendanceResponse arrive(Long userId, Long meetingId, ArriveRequest request) {
    return retryOnceOnConflict(() -> meetingService.arrive(userId, meetingId, request));
  }

  private static AttendanceResponse retryOnceOnConflict(Supplier<AttendanceResponse> action) {
    try {
      return action.get();
    } catch (ObjectOptimisticLockingFailureException e) {
      return action.get();
    }
  }
}
