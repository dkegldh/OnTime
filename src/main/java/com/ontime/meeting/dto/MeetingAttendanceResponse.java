package com.ontime.meeting.dto;

import com.ontime.meeting.domain.AttendanceStatus;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 회차 상세(와 실시간 {@code snapshot})의 멤버별 참석 상태. 출발/도착 응답({@link AttendanceResponse})에 커밋된 버전을 더한다.
 *
 * <p>버전은 DB 에서 읽은 커밋된 값이다. 출발/도착 응답은 커밋 전에 만들어져 버전을 싣지 않는다(실으려면 커밋 전에 flush 해야
 * 하고, 그러면 UPDATE 가 일찍 나가 행 잠금을 먼저 잡아 스케줄러와의 충돌 결과가 바뀐다).
 *
 * @param profileImageUrl 프로필 이미지. 없으면 null
 * @param departedAt 출발 시각. 출발 버튼을 누르지 않았으면 null (출발 없이 도착할 수 있음)
 * @param arrivedAt 도착 시각. 도착하지 않았으면 null
 * @param version 참석 행의 버전. 바뀔 때마다 커진다. 실시간 {@code attendance} 이벤트의 버전이 이 값보다 크지 않으면 이미
 *     반영된 것이다
 */
public record MeetingAttendanceResponse(
    Long userId,
    String nickname,
    @Nullable String profileImageUrl,
    AttendanceStatus status,
    @Nullable Instant departedAt,
    @Nullable Instant arrivedAt,
    long version) {}
