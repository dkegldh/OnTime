package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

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
  @DisplayName("Redis 로 보내기에 실패해도 예외를 던지지 않는다(이미 커밋된 요청을 실패시키지 않음)")
  void send_redisFailure_doesNotThrow() {
    // given
    willThrow(new RedisConnectionFailureException("down"))
        .given(redis)
        .convertAndSend(eq("meeting-events"), anyString());

    // when, then
    assertThatCode(() -> relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID)))
        .doesNotThrowAnyException();
    verify(redis, timeout(5_000)).convertAndSend(eq("meeting-events"), anyString());
  }

  @Test
  @DisplayName("Redis 가 응답하지 않아도 커밋한 스레드는 기다리지 않는다(버튼 응답·스케줄러가 멈추지 않음)")
  void send_redisHangs_callerDoesNotWait() throws Exception {
    // given
    CountDownLatch release = new CountDownLatch(1);
    willAnswer(
            invocation -> {
              release.await(10, TimeUnit.SECONDS);
              return 1L;
            })
        .given(redis)
        .convertAndSend(eq("meeting-events"), anyString());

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
  @DisplayName("넣은 순서대로 보낸다")
  void publish_keepsOrder() {
    // when
    for (long groupId = 1; groupId <= 20; groupId++) {
      relay.on(new MeetingEventPublisher.GroupChanged(groupId));
    }

    // then
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(redis, timeout(5_000).times(20)).convertAndSend(eq("meeting-events"), body.capture());
    assertThat(body.getAllValues())
        .extracting(json -> objectMapper.readValue(json, MeetingEventMessage.class).groupId())
        .containsExactly(
            1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L, 17L, 18L, 19L,
            20L);
  }
}
