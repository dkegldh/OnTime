package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.ontime.meeting.dto.MeetingEventMessage;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class MeetingEventRelayTest {

  private static final Long GROUP_ID = 1L;

  @Mock private StringRedisTemplate redis;
  private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();
  private MeetingEventRelay relay;

  @BeforeEach
  void setUp() {
    relay = new MeetingEventRelay(redis, objectMapper);
  }

  @AfterEach
  void tearDown() {
    relay.shutdown();
  }

  @Test
  @DisplayName("그룹 변경은 RESYNC 메시지로 meeting-events 채널에 보낸다")
  void groupChanged_sendsResyncMessage() {
    // when
    relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID));

    // then
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(redis, timeout(5_000)).convertAndSend(eq("meeting-events"), body.capture());
    MeetingEventMessage sent = objectMapper.readValue(body.getValue(), MeetingEventMessage.class);
    assertThat(sent.type()).isEqualTo(MeetingEventMessage.Type.RESYNC);
    assertThat(sent.groupId()).isEqualTo(GROUP_ID);
  }

  @Test
  @DisplayName("Redis 로 보내기가 한 번 실패해도 발행 스레드는 멈추지 않고 다음 메시지를 보낸다")
  void send_redisFailsOnce_nextMessageStillSent() {
    // given
    willThrow(new RedisConnectionFailureException("down"))
        .willReturn(1L)
        .given(redis)
        .convertAndSend(eq("meeting-events"), anyString());

    // when
    relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID));
    relay.on(new MeetingEventPublisher.GroupChanged(2L));

    // then
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(redis, timeout(5_000).times(2)).convertAndSend(eq("meeting-events"), body.capture());
    assertThat(body.getAllValues().get(1)).contains("\"groupId\":2");
  }

  @Test
  @DisplayName("Redis 가 응답하지 않아도 커밋한 스레드는 기다리지 않는다(버튼 응답·스케줄러가 멈추지 않음)")
  void send_redisHangs_callerDoesNotWait() throws Exception {
    // given
    CountDownLatch release = new CountDownLatch(1);
    blockSendsUntil(release);

    // when, then
    assertTimeoutPreemptively(
        Duration.ofSeconds(1),
        () -> {
          relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID));
          relay.on(new MeetingEventPublisher.GroupChanged(2L));
        });
    release.countDown();
    verify(redis, timeout(5_000).times(2)).convertAndSend(eq("meeting-events"), anyString());
  }

  @Test
  @DisplayName("Redis 가 멈춰 큐가 가득 차면 새 이벤트는 예외 없이 버리고, 앞서 넣은 것만 보낸다")
  void publish_queueFull_dropsWithoutThrowing() throws Exception {
    // given: 보내는 중 1건 + 큐 가득
    CountDownLatch release = new CountDownLatch(1);
    blockSendsUntil(release);
    relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID));
    verify(redis, timeout(5_000)).convertAndSend(eq("meeting-events"), anyString());
    for (int i = 0; i < MeetingEventRelay.QUEUE_CAPACITY; i++) {
      relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID));
    }

    // when, then
    assertThatCode(() -> relay.on(new MeetingEventPublisher.GroupChanged(999L)))
        .doesNotThrowAnyException();
    release.countDown();
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(redis, timeout(10_000).times(MeetingEventRelay.QUEUE_CAPACITY + 1))
        .convertAndSend(eq("meeting-events"), body.capture());
    assertThat(body.getAllValues()).noneMatch(json -> json.contains("\"groupId\":999"));
  }

  @Test
  @DisplayName("넣은 순서대로 보낸다(첫 보내기가 막혀 있어도 뒤 메시지가 앞지르지 않음)")
  void publish_keepsOrder() {
    // given
    CountDownLatch release = new CountDownLatch(1);
    blockSendsUntil(release);

    // when
    for (long groupId = 1; groupId <= 20; groupId++) {
      relay.on(new MeetingEventPublisher.GroupChanged(groupId));
    }
    release.countDown();

    // then
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(redis, timeout(5_000).times(20)).convertAndSend(eq("meeting-events"), body.capture());
    assertThat(body.getAllValues())
        .extracting(json -> objectMapper.readValue(json, MeetingEventMessage.class).groupId())
        .containsExactly(
            1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L, 17L, 18L, 19L,
            20L);
  }

  /** 첫 보내기를 {@code release} 가 풀릴 때까지 막는다. 그 뒤 보내기는 바로 끝난다. */
  private void blockSendsUntil(CountDownLatch release) {
    willAnswer(
            invocation -> {
              release.await(10, TimeUnit.SECONDS);
              return 1L;
            })
        .given(redis)
        .convertAndSend(eq("meeting-events"), anyString());
  }
}
