package com.ontime.meeting.dto;

import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 멤버별 참석 상태. 회차 상세의 참석 목록과 출발/도착 응답에 쓴다.
 *
 * @param profileImageUrl 프로필 이미지. 없으면 null
 * @param departedAt 출발 시각. 출발 버튼을 누르지 않았으면 null (출발 없이 도착할 수 있음)
 * @param arrivedAt 도착 시각. 도착하지 않았으면 null
 */
public record AttendanceResponse(
    Long userId,
    String nickname,
    @Nullable String profileImageUrl,
    AttendanceStatus status,
    @Nullable Instant departedAt,
    @Nullable Instant arrivedAt) {

  /** 사용자를 같이 읽어 둔(fetch join) 참석 행에서 만든다. */
  public static AttendanceResponse from(Attendance attendance) {
    return new AttendanceResponse(
        attendance.getUser().getId(),
        attendance.getUser().getNickname(),
        attendance.getUser().getProfileImageUrl(),
        attendance.getStatus(),
        attendance.getDepartedAt(),
        attendance.getArrivedAt());
  }
}
