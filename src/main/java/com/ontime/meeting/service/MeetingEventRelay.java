package com.ontime.meeting.service;

import com.ontime.meeting.dto.AttendanceChangedEvent;
import com.ontime.meeting.dto.MeetingEventMessage;
import com.ontime.meeting.dto.MeetingStatusChangedEvent;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
 * <p>커밋 뒤({@code AFTER_COMMIT})에만 보내므로 롤백된 변경(거절, 낙관적 락 충돌)은 나가지 않는다.
 *
 * <p>보내기는 전용 스레드 하나의 큐에서 한다. 커밋한 스레드(버튼 요청, 지각 스케줄러)에서 바로 보내면 Redis 장애 때 명령 시간
 * 초과만큼 응답과 스케줄러가 멈춘다. 스레드가 하나라 이 인스턴스에서 커밋된 순서대로 나간다. 큐가 가득 차면(Redis 가 오래 멈춤)
 * 새 이벤트는 버리고 로그를 남긴다. 보내기에 실패해도 그 이벤트만 빠지고, 프론트는 다시 연결할 때 {@code snapshot} 으로 맞춘다.
 */
@Slf4j
@Component
public class MeetingEventRelay {

  public static final String CHANNEL = "meeting-events";
  static final int QUEUE_CAPACITY = 10_000;

  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;
  private final ThreadPoolExecutor executor;

  public MeetingEventRelay(StringRedisTemplate redis, ObjectMapper objectMapper) {
    this.redis = redis;
    this.objectMapper = objectMapper;
    this.executor =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            runnable -> {
              Thread thread = new Thread(runnable, "meeting-events-publish");
              thread.setDaemon(true);
              return thread;
            });
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void on(MeetingEventPublisher.AttendanceChanged event) {
    var attendance = event.attendance();
    publish(
        MeetingEventMessage.attendance(
            attendance.getMeeting().getId(), AttendanceChangedEvent.from(attendance)));
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void on(MeetingEventPublisher.MeetingStatusChanged event) {
    var meeting = event.meeting();
    publish(
        MeetingEventMessage.meeting(
            new MeetingStatusChangedEvent(meeting.getId(), meeting.getStatus())));
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void on(MeetingEventPublisher.GroupChanged event) {
    publish(MeetingEventMessage.resync(event.groupId()));
  }

  /** 보낼 큐에 넣는다. 기다리지 않는다. 앞서 넣은 메시지보다 먼저 나가지 않는다. */
  public void publish(MeetingEventMessage message) {
    String json = objectMapper.writeValueAsString(message);
    try {
      executor.execute(() -> send(message, json));
    } catch (RejectedExecutionException e) {
      if (executor.isShutdown()) {
        log.info("종료 중이라 회차 실시간 이벤트를 보내지 않습니다. type={}, meetingId={}, groupId={}",
            message.type(), message.meetingId(), message.groupId());
      } else {
        log.warn("회차 실시간 이벤트 큐가 가득 차 버립니다. type={}, meetingId={}, groupId={}",
            message.type(), message.meetingId(), message.groupId());
      }
    }
  }

  @PreDestroy
  void shutdown() {
    executor.shutdownNow();
  }

  private void send(MeetingEventMessage message, String json) {
    try {
      redis.convertAndSend(CHANNEL, json);
    } catch (RuntimeException e) {
      log.warn("회차 실시간 이벤트를 보내지 못했습니다. type={}, meetingId={}, groupId={}, cause={}",
          message.type(), message.meetingId(), message.groupId(), e.toString());
    }
  }
}
