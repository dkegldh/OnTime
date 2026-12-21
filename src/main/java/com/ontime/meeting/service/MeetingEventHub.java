package com.ontime.meeting.service;

import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.MeetingEventMessage;
import com.ontime.meeting.dto.ResyncEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 이 인스턴스에 붙은 회차 실시간 연결(SSE)을 들고, Redis 로 받은 이벤트({@link MeetingEventMessage})를 대상 연결에 보낸다.
 *
 * <p>연결은 {@code snapshot} 을 보내기 전에 등록한다. 그 사이에 온 이벤트는 연결에 쌓아 두었다가 {@code snapshot} 뒤에 보낸다.
 * 그래서 {@code snapshot} 에 이미 반영된 이벤트가 뒤에 올 수 있고, 프론트는 참석 행의 {@code version} 으로 거른다.
 *
 * <p>연결 하나에 보내기는 한 번에 하나씩 한다(연결마다 잠금). 보내기에 실패한 연결(클라이언트 종료)은 바로 목록에서 지운다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MeetingEventHub {

  static final String SNAPSHOT = "snapshot";
  static final String ATTENDANCE = "attendance";
  static final String MEETING = "meeting";
  static final String RESYNC = "resync";

  private final ObjectMapper objectMapper;

  private final Map<Long, Set<Connection>> connectionsByMeeting = new ConcurrentHashMap<>();

  /**
   * 회차 연결을 등록한다. 아직 {@code snapshot} 을 보내지 않은 상태라 이벤트는 쌓아 둔다. 연결이 끝나면(완료, 시간 초과, 오류)
   * 목록에서 지운다.
   */
  public Connection register(Long meetingId, Long groupId, SseEmitter emitter) {
    Connection connection = new Connection(meetingId, groupId, emitter);
    connectionsByMeeting
        .computeIfAbsent(meetingId, id -> ConcurrentHashMap.newKeySet())
        .add(connection);
    emitter.onCompletion(() -> remove(connection));
    emitter.onTimeout(connection::close);
    emitter.onError(error -> remove(connection));
    return connection;
  }

  /** Redis 채널에서 받은 메시지 하나를 대상 연결에 보낸다. 읽을 수 없는 메시지는 버린다. */
  public void onMessage(String json) {
    MeetingEventMessage message;
    try {
      message = objectMapper.readValue(json, MeetingEventMessage.class);
    } catch (JacksonException e) {
      log.warn("읽을 수 없는 회차 실시간 이벤트를 버립니다. cause={}", e.toString());
      return;
    }
    if (message.type() == null) {
      log.warn("종류가 없는 회차 실시간 이벤트를 버립니다.");
      return;
    }
    switch (message.type()) {
      case ATTENDANCE ->
          connectionsOf(message.meetingId())
              .forEach(c -> c.send(ATTENDANCE, message.attendance(), false));
      case MEETING -> {
        boolean closed = message.meeting().status() == MeetingStatus.CLOSED;
        connectionsOf(message.meetingId()).forEach(c -> c.send(MEETING, message.meeting(), closed));
      }
      case RESYNC ->
          allConnections().stream()
              .filter(c -> c.groupId.equals(message.groupId()))
              .forEach(c -> c.send(RESYNC, new ResyncEvent(c.meetingId), true));
    }
  }

  /** 하트비트. 프록시가 이벤트 없는 연결을 유휴로 보고 끊지 않도록 SSE 주석 줄을 보낸다. */
  @Scheduled(fixedDelayString = "${ontime.meeting-events.heartbeat-interval}")
  public void sendHeartbeats() {
    allConnections().forEach(Connection::heartbeat);
  }

  /** 이 인스턴스에 붙은 회차 연결 수. */
  public int connectionCount(Long meetingId) {
    return connectionsOf(meetingId).size();
  }

  void remove(Connection connection) {
    connectionsByMeeting.computeIfPresent(
        connection.meetingId,
        (id, connections) -> {
          connections.remove(connection);
          return connections.isEmpty() ? null : connections;
        });
  }

  private Set<Connection> connectionsOf(Long meetingId) {
    if (meetingId == null) {
      return Set.of();
    }
    return connectionsByMeeting.getOrDefault(meetingId, Set.of());
  }

  private List<Connection> allConnections() {
    return connectionsByMeeting.values().stream().flatMap(Set::stream).toList();
  }

  /** 회차 연결 하나. 보내기·닫기는 이 객체의 잠금 안에서 한 번에 하나씩 한다. */
  public final class Connection {

    private final Long meetingId;
    private final Long groupId;
    private final SseEmitter emitter;
    private final List<PendingEvent> pending = new ArrayList<>();
    private boolean started;
    private boolean closed;

    private Connection(Long meetingId, Long groupId, SseEmitter emitter) {
      this.meetingId = meetingId;
      this.groupId = groupId;
      this.emitter = emitter;
    }

    /**
     * 첫 이벤트 {@code snapshot} 을 보내고, 그 전에 쌓인 이벤트를 받은 순서대로 보낸다. {@code closeAfter} 면(이미 끝난 회차)
     * 보낸 뒤 닫는다.
     */
    public synchronized void start(Object snapshot, boolean closeAfter) {
      if (closed) {
        return;
      }
      started = true;
      if (!write(SNAPSHOT, snapshot)) {
        return;
      }
      for (PendingEvent event : pending) {
        if (!write(event.name(), event.data()) || event.terminal()) {
          close();
          return;
        }
      }
      pending.clear();
      if (closeAfter) {
        close();
      }
    }

    /** 이벤트를 보낸다. {@code snapshot} 전이면 쌓아 둔다. {@code terminal} 이면 보낸 뒤 닫는다. */
    synchronized void send(String name, Object data, boolean terminal) {
      if (closed) {
        return;
      }
      if (!started) {
        pending.add(new PendingEvent(name, data, terminal));
        return;
      }
      if (write(name, data) && terminal) {
        close();
      }
    }

    synchronized void heartbeat() {
      if (closed || !started) {
        return;
      }
      try {
        emitter.send(SseEmitter.event().comment("heartbeat"));
      } catch (IOException | IllegalStateException e) {
        fail();
      }
    }

    /** 연결을 닫는다(서버가 끝냄). 이미 닫혔으면 아무것도 하지 않는다. */
    public synchronized void close() {
      if (closed) {
        return;
      }
      closed = true;
      remove(this);
      emitter.complete();
    }

    private boolean write(String name, Object data) {
      try {
        emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        return true;
      } catch (IOException | IllegalStateException e) {
        // 클라이언트가 끊었거나 이미 끝난 연결. 서블릿 컨테이너가 오류를 알리므로 complete 는 부르지 않는다.
        fail();
        return false;
      }
    }

    private void fail() {
      closed = true;
      remove(this);
    }
  }

  private record PendingEvent(String name, Object data, boolean terminal) {}
}
