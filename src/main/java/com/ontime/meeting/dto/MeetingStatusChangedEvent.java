package com.ontime.meeting.dto;

import com.ontime.meeting.domain.MeetingStatus;

/**
 * 실시간 이벤트 {@code meeting}: 회차 상태가 바뀜. 상태는 {@code SCHEDULED → ONGOING → CLOSED} 로만 가므로, 가진 값보다 앞선
 * 상태가 오면 버린다. {@code CLOSED} 를 보낸 뒤 서버가 스트림을 닫는다.
 */
public record MeetingStatusChangedEvent(Long meetingId, MeetingStatus status) {}
