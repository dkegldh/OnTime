package com.ontime.meeting.dto;

import java.time.Instant;

/**
 * 그룹의 다음 회차: 아직 시작하지 않은 회차 중 약속 시각이 가장 이른 회차. 그룹 목록이 그룹마다 함께 보여 준다.
 *
 * @param groupId 회차의 그룹 id
 * @param meetingId 회차 id
 * @param meetingAt 약속 일시
 */
public record NextMeeting(Long groupId, Long meetingId, Instant meetingAt) {}
