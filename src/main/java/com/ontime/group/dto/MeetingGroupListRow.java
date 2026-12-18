package com.ontime.group.dto;

import com.ontime.group.domain.GroupRole;
import com.ontime.group.domain.GroupType;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * 내 그룹 목록 조회 쿼리의 한 행. 응답({@link MeetingGroupSummary})은 여기에 그룹별 다음 회차를 합쳐 만든다. 컨트롤러 밖으로
 * 내보내지 않는다.
 */
public record MeetingGroupListRow(
    Long id,
    String name,
    GroupType type,
    String placeName,
    LocalDate startDate,
    LocalTime meetingTime,
    GroupRole myRole) {}
