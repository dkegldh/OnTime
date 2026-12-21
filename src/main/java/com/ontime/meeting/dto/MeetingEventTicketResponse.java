package com.ontime.meeting.dto;

import java.time.Instant;

/**
 * 회차 실시간 연결 토큰. {@code GET /api/v1/meetings/{meetingId}/events?ticket=} 에 한 번만 쓸 수 있다.
 *
 * @param expiresAt 이 시각 전에 연결해야 한다
 */
public record MeetingEventTicketResponse(String ticket, Instant expiresAt) {}
