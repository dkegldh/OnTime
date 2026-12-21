package com.ontime.meeting.dto;

import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 실시간 이벤트 {@code attendance}: 참석 행 하나의 바뀐 뒤 값. 프론트는 {@code userId} 로 회차 상세의 참석 행을 찾아 바꾼다.
 *
 * <p>이 이벤트가 연결 직후의 {@code snapshot} 보다 먼저 커밋된 변경일 수 있어, {@code version} 이 가진 값보다 크지 않으면
 * 버린다. 닉네임·프로필은 바뀌지 않으므로 싣지 않는다.
 *
 * @param departedAt 출발 시각. 출발하지 않았으면 null
 * @param arrivedAt 도착 시각. 도착하지 않았으면 null
 * @param version 커밋된 참석 행의 버전
 */
public record AttendanceChangedEvent(
    Long userId,
    AttendanceStatus status,
    @Nullable Instant departedAt,
    @Nullable Instant arrivedAt,
    long version) {

  /** 커밋된 뒤의 참석 행에서 만든다. 사용자는 id 만 읽으므로 지연 로딩 프록시여도 된다. */
  public static AttendanceChangedEvent from(Attendance attendance) {
    return new AttendanceChangedEvent(
        attendance.getUser().getId(),
        attendance.getStatus(),
        attendance.getDepartedAt(),
        attendance.getArrivedAt(),
        attendance.getVersion());
  }
}
