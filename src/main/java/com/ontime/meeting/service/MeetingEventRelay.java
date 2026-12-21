package com.ontime.meeting.service;

import com.ontime.meeting.dto.AttendanceChangedEvent;
import com.ontime.meeting.dto.MeetingEventMessage;
import com.ontime.meeting.dto.MeetingStatusChangedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

/**
 * 커밋된 회차 변경을 Redis 채널 {@value #CHANNEL} 로 모든 인스턴스에 보낸다. 이 인스턴스의 연결도 Redis 를 거쳐 받는다
 * ({@link MeetingEventHub}).
 *
 * <p>커밋 뒤({@code AFTER_COMMIT})에만 보내므로 롤백된 변경(거절, 낙관적 락 충돌)은 나가지 않는다. 보내기에 실패해도(Redis
 * 장애) 이미 커밋된 요청이나 스케줄러 처리는 실패시키지 않는다. 그 이벤트만 빠지고, 프론트는 다시 연결할 때 {@code snapshot}
 * 으로 맞춘다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MeetingEventRelay {

  public static final String CHANNEL = "meeting-events";

  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void on(MeetingEventPublisher.AttendanceChanged event) {
    var attendance = event.attendance();
    send(
        MeetingEventMessage.attendance(
            attendance.getMeeting().getId(), AttendanceChangedEvent.from(attendance)));
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void on(MeetingEventPublisher.MeetingStatusChanged event) {
    var meeting = event.meeting();
    send(
        MeetingEventMessage.meeting(
            new MeetingStatusChangedEvent(meeting.getId(), meeting.getStatus())));
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void on(MeetingEventPublisher.GroupChanged event) {
    send(MeetingEventMessage.resync(event.groupId()));
  }

  private void send(MeetingEventMessage message) {
    try {
      redis.convertAndSend(CHANNEL, objectMapper.writeValueAsString(message));
    } catch (RuntimeException e) {
      // 커밋은 끝났으므로 던지지 않는다. 연결한 프론트는 이 변경을 다시 연결할 때 snapshot 으로 받는다.
      log.warn("회차 실시간 이벤트를 보내지 못했습니다. type={}, meetingId={}, groupId={}, cause={}",
          message.type(), message.meetingId(), message.groupId(), e.toString());
    }
  }
}
