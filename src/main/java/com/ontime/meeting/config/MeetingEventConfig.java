package com.ontime.meeting.config;

import com.ontime.meeting.service.MeetingEventHub;
import com.ontime.meeting.service.MeetingEventRelay;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 회차 실시간 상태(SSE): 설정 값과 Redis 채널 구독. */
@Configuration
@EnableConfigurationProperties(MeetingEventProperties.class)
public class MeetingEventConfig {

  @Bean
  public RedisMessageListenerContainer meetingEventListenerContainer(
      RedisConnectionFactory connectionFactory,
      MeetingEventHub hub) {
    RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    container.setConnectionFactory(connectionFactory);
    container.setTaskExecutor(dispatchExecutor());
    container.addMessageListener(
        (message, pattern) -> hub.onMessage(new String(message.getBody(), StandardCharsets.UTF_8)),
        new ChannelTopic(MeetingEventRelay.CHANNEL));
    return container;
  }

  /**
   * 받은 메시지를 스레드 하나에서 받은 순서대로 처리한다. 스레드를 여럿 쓰면 같은 회차의 이벤트 순서가 뒤바뀌어, 예를 들어 회차
   * {@code CLOSED} 로 연결을 닫은 뒤에 같은 트랜잭션의 결석 이벤트가 와서 빠질 수 있다. Redis 입출력 스레드에서 직접 SSE 를 쓰지
   * 않도록 별도 스레드를 둔다.
   *
   * <p>빈으로 등록하지 않는다. {@code Executor} 빈이 생기면 Spring Boot 가 기본 {@code applicationTaskExecutor} 를 만들지
   * 않는다. 데몬 스레드라 종료를 막지 않는다.
   */
  private static ThreadPoolTaskExecutor dispatchExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(1);
    executor.setMaxPoolSize(1);
    executor.setDaemon(true);
    executor.setThreadNamePrefix("meeting-events-");
    executor.initialize();
    return executor;
  }
}
