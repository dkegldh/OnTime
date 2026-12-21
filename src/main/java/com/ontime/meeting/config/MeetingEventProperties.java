package com.ontime.meeting.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 회차 실시간 상태(SSE) 설정.
 *
 * @param ticketTtl 연결 토큰 유효 시간
 * @param connectionTimeout 연결 하나의 최대 시간. 지나면 서버가 닫고 프론트가 다시 연결한다
 * @param heartbeatInterval 하트비트(SSE 주석 줄) 간격. 프록시가 유휴 연결을 끊지 않게 한다
 */
@Validated
@ConfigurationProperties("ontime.meeting-events")
public record MeetingEventProperties(
    @NotNull Duration ticketTtl,
    @NotNull Duration connectionTimeout,
    @NotNull Duration heartbeatInterval) {}
