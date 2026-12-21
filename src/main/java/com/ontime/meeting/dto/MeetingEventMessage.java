package com.ontime.meeting.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.jspecify.annotations.Nullable;

/**
 * 인스턴스 사이에 Redis pub/sub 로 나르는 회차 이벤트. 받은 인스턴스는 자기에게 붙은 연결 중 대상에게만 SSE 로 보낸다.
 *
 * <ul>
 *   <li>{@code ATTENDANCE}: {@code meetingId} 회차의 연결에 {@code attendance} 를 보낸다.
 *   <li>{@code MEETING}: {@code meetingId} 회차의 연결에 {@code meeting} 을 보낸다.
 *   <li>{@code RESYNC}: {@code groupId} 그룹의 모든 회차 연결에 {@code resync} 를 보낸다.
 * </ul>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MeetingEventMessage(
    Type type,
    @Nullable Long meetingId,
    @Nullable Long groupId,
    @Nullable AttendanceChangedEvent attendance,
    @Nullable MeetingStatusChangedEvent meeting) {

  public enum Type {
    ATTENDANCE,
    MEETING,
    RESYNC
  }

  public static MeetingEventMessage attendance(Long meetingId, AttendanceChangedEvent event) {
    return new MeetingEventMessage(Type.ATTENDANCE, meetingId, null, event, null);
  }

  public static MeetingEventMessage meeting(MeetingStatusChangedEvent event) {
    return new MeetingEventMessage(Type.MEETING, event.meetingId(), null, null, event);
  }

  public static MeetingEventMessage resync(Long groupId) {
    return new MeetingEventMessage(Type.RESYNC, null, groupId, null, null);
  }
}
