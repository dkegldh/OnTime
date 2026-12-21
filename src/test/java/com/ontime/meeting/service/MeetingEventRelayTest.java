package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;

import com.ontime.meeting.dto.MeetingEventMessage;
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

  @Test
  @DisplayName("그룹 변경은 RESYNC 메시지로 meeting-events 채널에 보낸다")
  void groupChanged_sendsResyncMessage() {
    // when
    relay.on(new MeetingEventPublisher.GroupChanged(GROUP_ID));

    // then
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(redis).convertAndSend(eq("meeting-events"), body.capture());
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
  }
}
