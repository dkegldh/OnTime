package com.ontime.group.dto;

import com.ontime.group.domain.GroupRole;
import com.ontime.group.domain.GroupType;
import com.ontime.meeting.dto.NextMeeting;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.jspecify.annotations.Nullable;

/**
 * 그룹 목록의 한 항목.
 *
 * @param nextMeetingId 다음 회차 id. 시작 전 회차가 없으면 null
 * @param nextMeetingAt 다음 회차의 약속 일시(UTC). 시작 전 회차(SCHEDULED 이고 약속 시각이 서버 시각보다 뒤) 중 가장 이른
 *     회차다. 약속 시각 정각부터는 시작한 회차라 다음 회차가 아니다. 시작 전 회차가 없으면(일회성 약속이 시작함, 정기 모임의 마지막
 *     회차가 시작함) null
 */
public record MeetingGroupSummary(
    Long id,
    String name,
    GroupType type,
    String placeName,
    LocalDate startDate,
    LocalTime meetingTime,
    GroupRole myRole,
    @Schema(description = "다음 회차 id. 시작 전 회차가 없으면 null") @Nullable Long nextMeetingId,
    @Schema(
            description =
                "다음 회차의 약속 일시(UTC). 시작 전 회차(약속 시각이 서버 시각보다 뒤) 중 가장 이른 회차이며, 약속 시각"
                    + " 정각부터는 다음 회차가 아닙니다. 시작 전 회차가 없으면 null")
        @Nullable
        Instant nextMeetingAt) {

  /** 목록 행에 다음 회차를 합친다. {@code next} 가 null 이면 다음 회차 필드도 null 이다. */
  public static MeetingGroupSummary of(MeetingGroupListRow row, @Nullable NextMeeting next) {
    return new MeetingGroupSummary(
        row.id(),
        row.name(),
        row.type(),
        row.placeName(),
        row.startDate(),
        row.meetingTime(),
        row.myRole(),
        next == null ? null : next.meetingId(),
        next == null ? null : next.meetingAt());
  }
}
