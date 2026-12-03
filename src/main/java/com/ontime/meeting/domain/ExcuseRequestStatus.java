package com.ontime.meeting.domain;

/**
 * 빠지기 신청의 저장 상태.
 *
 * <p>{@code PENDING} 은 "아직 승인할 수 있음"이 아니라 "방장이 처리하지 않은 신청"이다. 마감이 지났는지는 저장하지 않고 서버 시각으로
 * 판정한다. 응답 상태는 {@link ExcuseRequestState} 다.
 */
public enum ExcuseRequestStatus {
  PENDING,
  APPROVED,
  REJECTED,
  CANCELED
}
