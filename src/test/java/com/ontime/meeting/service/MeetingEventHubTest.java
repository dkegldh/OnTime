package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.meeting.config.MeetingEventProperties;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.AttendanceChangedEvent;
import com.ontime.meeting.dto.MeetingEventMessage;
import com.ontime.meeting.dto.MeetingStatusChangedEvent;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.IOException;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 연결 하나의 보내기 순서. 연결은 snapshot 전에 등록되므로, 그 사이에 온 이벤트를 쌓았다가 snapshot 뒤에 받은 순서대로 보내야
 * 한다. 실제 HTTP 흐름은 {@code MeetingEventStreamTest} 가 본다.
 */
class MeetingEventHubTest {

  private static final Long MEETING_ID = 100L;
  private static final Long GROUP_ID = 1L;
  private static final Long OTHER_GROUP_ID = 2L;

  private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();
  private MeetingEventHub hub;

  @BeforeEach
  void setUp() {
    hub =
        new MeetingEventHub(
            objectMapper,
            new MeetingEventProperties(
                Duration.ofSeconds(15), Duration.ofMinutes(30), Duration.ofSeconds(15)));
  }

  /** 보낸 이벤트 이름과 완료 여부를 기록한다. {@code failOnSend} 면 보내기가 IOException 으로 실패한다(클라이언트 종료). */
  private static final class RecordingEmitter extends SseEmitter {
    final List<String> names = new ArrayList<>();
    boolean completed;
    boolean failOnSend;
    Runnable timeoutCallback;
    Consumer<Throwable> errorCallback;

    @Override
    public synchronized void onTimeout(Runnable callback) {
      timeoutCallback = callback;
    }

    @Override
    public synchronized void onError(Consumer<Throwable> callback) {
      errorCallback = callback;
    }

    @Override
    public void send(SseEventBuilder builder) throws IOException {
      if (failOnSend) {
        throw new IOException("끊김");
      }
      String head = builder.build().iterator().next().getData().toString();
      names.add(head.startsWith("event:") ? head.substring(6, head.indexOf('\n')) : head.strip());
    }

    @Override
    public void complete() {
      completed = true;
    }
  }

  private String attendanceMessage(long version) {
    return objectMapper.writeValueAsString(
        MeetingEventMessage.attendance(
            MEETING_ID,
            new AttendanceChangedEvent(10L, AttendanceStatus.MOVING, null, null, version)));
  }

  private String meetingMessage(MeetingStatus status) {
    return objectMapper.writeValueAsString(
        MeetingEventMessage.meeting(new MeetingStatusChangedEvent(MEETING_ID, status)));
  }

  @Test
  @DisplayName("snapshot 전에 온 이벤트는 쌓았다가 snapshot 뒤에 받은 순서대로 보낸다")
  void start_withPendingEvents_sendsSnapshotFirstThenPendingInOrder() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    MeetingEventHub.Connection connection = hub.register(MEETING_ID, GROUP_ID, emitter);
    hub.onMessage(meetingMessage(MeetingStatus.ONGOING));
    hub.onMessage(attendanceMessage(1));
    assertThat(emitter.names).isEmpty();

    // when
    connection.start(Map.of("id", MEETING_ID), false);
    hub.onMessage(attendanceMessage(2));

    // then
    assertThat(emitter.names).containsExactly("snapshot", "meeting", "attendance", "attendance");
    assertThat(emitter.completed).isFalse();
    assertThat(hub.connectionCount(MEETING_ID)).isEqualTo(1);
  }

  @Test
  @DisplayName("쌓인 이벤트 중 CLOSED 가 있으면 snapshot 과 그때까지의 이벤트를 보내고 닫는다")
  void start_withPendingClosed_sendsUpToClosedAndCompletes() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    MeetingEventHub.Connection connection = hub.register(MEETING_ID, GROUP_ID, emitter);
    hub.onMessage(attendanceMessage(1));
    hub.onMessage(meetingMessage(MeetingStatus.CLOSED));

    // when
    connection.start(Map.of("id", MEETING_ID), false);
    hub.onMessage(attendanceMessage(2));

    // then
    assertThat(emitter.names).containsExactly("snapshot", "attendance", "meeting");
    assertThat(emitter.completed).isTrue();
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }

  @Test
  @DisplayName("끝난 회차의 snapshot 이면 보내고 바로 닫는다")
  void start_closeAfter_completesAfterSnapshot() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    MeetingEventHub.Connection connection = hub.register(MEETING_ID, GROUP_ID, emitter);

    // when
    connection.start(Map.of("id", MEETING_ID), true);

    // then
    assertThat(emitter.names).containsExactly("snapshot");
    assertThat(emitter.completed).isTrue();
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }

  @Test
  @DisplayName("resync 는 같은 그룹의 연결에만 보내고 닫는다")
  void resync_onlySameGroup_sendsAndCompletes() {
    // given
    RecordingEmitter same = new RecordingEmitter();
    RecordingEmitter other = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, same).start(Map.of(), false);
    hub.register(200L, OTHER_GROUP_ID, other).start(Map.of(), false);

    // when
    hub.onMessage(objectMapper.writeValueAsString(MeetingEventMessage.resync(GROUP_ID)));

    // then
    assertThat(same.names).containsExactly("snapshot", "resync");
    assertThat(same.completed).isTrue();
    assertThat(other.names).containsExactly("snapshot");
    assertThat(other.completed).isFalse();
  }

  @Test
  @DisplayName("보내기에 실패한 연결(클라이언트 종료)은 목록에서 지우고 이후 이벤트를 보내지 않는다")
  void send_failure_removesConnection() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, emitter).start(Map.of(), false);
    emitter.failOnSend = true;

    // when
    hub.onMessage(attendanceMessage(1));

    // then
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
    emitter.failOnSend = false;
    hub.onMessage(attendanceMessage(2));
    assertThat(emitter.names).containsExactly("snapshot");
  }

  @Test
  @DisplayName("하트비트가 실패한 연결은 목록에서 지운다")
  void heartbeat_sendFails_removesConnection() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, emitter).start(Map.of(), false);
    emitter.failOnSend = true;

    // when
    hub.sendHeartbeats();

    // then
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }

  @Test
  @DisplayName("snapshot 전 연결에는 하트비트를 보내지 않는다")
  void heartbeat_beforeSnapshot_skipped() {
    // given
    RecordingEmitter pending = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, pending);

    // when
    hub.sendHeartbeats();

    // then
    assertThat(pending.names).isEmpty();
    assertThat(hub.connectionCount(MEETING_ID)).isEqualTo(1);
  }

  @Test
  @DisplayName("다른 회차의 CLOSED 는 보내지 않고 내 연결을 닫지 않는다")
  void meetingEvent_otherMeeting_notSentAndConnectionOpen() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, emitter).start(Map.of(), false);

    // when
    hub.onMessage(
        objectMapper.writeValueAsString(
            MeetingEventMessage.meeting(new MeetingStatusChangedEvent(200L, MeetingStatus.CLOSED))));

    // then
    assertThat(emitter.names).containsExactly("snapshot");
    assertThat(emitter.completed).isFalse();
    assertThat(hub.connectionCount(MEETING_ID)).isEqualTo(1);
  }

  @Test
  @DisplayName("연결 시간이 지나면(timeout 콜백) 서버가 닫고 목록에서 지운다")
  void register_onTimeout_closesAndRemoves() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, emitter).start(Map.of(), false);

    // when
    emitter.timeoutCallback.run();

    // then
    assertThat(emitter.completed).isTrue();
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }

  @Test
  @DisplayName("연결 오류(error 콜백)가 나면 목록에서 지운다")
  void register_onError_removes() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, emitter).start(Map.of(), false);

    // when
    emitter.errorCallback.accept(new IOException("끊김"));

    // then
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }

  @Test
  @DisplayName("읽을 수 없는 JSON 이나 종류가 없는 메시지는 던지지 않고 버리며, 연결은 다음 이벤트를 받는다")
  void onMessage_invalid_ignoredAndConnectionKeepsReceiving() {
    // given
    RecordingEmitter emitter = new RecordingEmitter();
    hub.register(MEETING_ID, GROUP_ID, emitter).start(Map.of(), false);

    // when, then
    assertThatCode(() -> hub.onMessage("{not json")).doesNotThrowAnyException();
    assertThatCode(() -> hub.onMessage("{\"meetingId\":" + MEETING_ID + "}"))
        .doesNotThrowAnyException();
    hub.onMessage(attendanceMessage(1));
    assertThat(emitter.names).containsExactly("snapshot", "attendance");
  }
}
