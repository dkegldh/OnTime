package com.ontime.meeting.domain;

/**
 * 응답에 보여주는 빠지기 신청 상태. 저장 상태({@link ExcuseRequestStatus})와 서버 시각으로 계산한다.
 *
 * <p>{@code EXPIRED} 는 방장이 처리하지 않은 채({@code PENDING}) 빠지기 마감(약속 24시간 전 정각)이 지난 신청이다. 저장하지
 * 않으므로 DB에는 {@code PENDING} 으로 남는다.
 */
public enum ExcuseRequestState {
  PENDING,
  APPROVED,
  REJECTED,
  CANCELED,
  EXPIRED
}
