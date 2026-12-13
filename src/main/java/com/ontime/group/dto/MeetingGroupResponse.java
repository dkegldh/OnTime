package com.ontime.group.dto;

import com.ontime.group.domain.FineType;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.GroupRole;
import com.ontime.group.domain.GroupType;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Weekday;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 그룹 상세. 생성, 수정 응답도 같은 형식이다.
 *
 * @param endDate 정기 모임의 종료일. 일회성이면 null
 * @param daysOfWeek 정기 모임의 요일. 일회성이면 null
 * @param penaltyText 벌칙 문구. MONEY 그룹이면 null
 */
public record MeetingGroupResponse(
    Long id,
    String name,
    GroupType type,
    String placeName,
    double latitude,
    double longitude,
    LocalDate startDate,
    @Nullable LocalDate endDate,
    @Nullable List<Weekday> daysOfWeek,
    LocalTime meetingTime,
    int graceMinutes,
    int absentAfterMinutes,
    int arrivalRadiusM,
    FineType fineType,
    long fineAmount,
    @Nullable String penaltyText,
    GroupRole myRole,
    Instant createdAt) {

  public static MeetingGroupResponse of(GroupMember membership) {
    MeetingGroup group = membership.getGroup();
    return new MeetingGroupResponse(
        group.getId(),
        group.getName(),
        group.getType(),
        group.getPlace().getName(),
        group.getPlace().getLatitude(),
        group.getPlace().getLongitude(),
        group.getStartDate(),
        group.getEndDate(),
        group.getDaysOfWeek() == null ? null : group.getDaysOfWeek().toList(),
        group.getMeetingTime(),
        group.getArrivalRule().getGraceMinutes(),
        group.getArrivalRule().getAbsentAfterMinutes(),
        group.getArrivalRule().getArrivalRadiusM(),
        group.getFineRule().getFineType(),
        group.getFineRule().getFineAmount(),
        group.getFineRule().getPenaltyText(),
        membership.getRole(),
        group.getCreatedAt());
  }
}
