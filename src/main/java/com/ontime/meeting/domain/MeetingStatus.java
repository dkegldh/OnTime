package com.ontime.meeting.domain;

/**
 * 회차 상태. 만들 때는 SCHEDULED이고, 지각/결석 스케줄러가 약속 시각 정각부터 ONGOING, 결석 시각 정각부터 CLOSED로 바꾼다.
 */
public enum MeetingStatus {
  SCHEDULED,
  ONGOING,
  CLOSED
}
