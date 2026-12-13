package com.ontime.meeting.dto;

import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.ExcuseRequest;
import com.ontime.meeting.domain.ExcuseRequestState;
import com.ontime.meeting.domain.Meeting;
import com.ontime.user.domain.User;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 빠지기 신청. {@code status} 는 저장 상태와 서버 시각으로 계산한 상태다(마감이 지난 PENDING은 EXPIRED).
 *
 * @param profileImageUrl 프로필 이미지. 없으면 null
 * @param reason 사유. 비워서 신청했으면 null
 * @param deadlineAt 빠지기 마감 시각(약속 24시간 전). 이 시각 정각부터 승인·거절·취소할 수 없다.
 * @param decidedAt 승인·거절·취소한 시각. 처리되지 않았으면 null
 */
public record ExcuseRequestResponse(
    Long id,
    Long meetingId,
    Instant meetingAt,
    Long userId,
    String nickname,
    @Nullable String profileImageUrl,
    ExcuseRequestState status,
    @Nullable String reason,
    Instant deadlineAt,
    Instant createdAt,
    @Nullable Instant decidedAt) {

  /** 참석 행, 사용자, 회차를 같이 읽어 둔(fetch join) 신청에서 만든다. */
  public static ExcuseRequestResponse of(ExcuseRequest request, Instant now) {
    Attendance attendance = request.getAttendance();
    Meeting meeting = attendance.getMeeting();
    User user = attendance.getUser();
    return new ExcuseRequestResponse(
        request.getId(),
        meeting.getId(),
        meeting.getMeetingAt(),
        user.getId(),
        user.getNickname(),
        user.getProfileImageUrl(),
        request.stateAt(now),
        request.getReason(),
        meeting.excuseDeadline(),
        request.getCreatedAt(),
        request.getDecidedAt());
  }
}
