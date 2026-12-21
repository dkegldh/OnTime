package com.ontime.global.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ErrorCode {
  VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "입력값을 확인해 주세요."),
  UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요해요."),
  INVALID_LOGIN_CODE(HttpStatus.UNAUTHORIZED, "로그인 정보가 만료됐어요. 다시 로그인해 주세요."),
  INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "로그인이 만료됐어요. 다시 로그인해 주세요."),
  MEETING_EVENT_TICKET_INVALID(
      HttpStatus.UNAUTHORIZED, "실시간 연결 정보가 만료됐어요. 다시 연결해 주세요."),
  NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 주소를 찾을 수 없어요."),
  METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식이에요."),
  UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식이에요."),
  INTERNAL_SERVER_ERROR(
      HttpStatus.INTERNAL_SERVER_ERROR, "일시적인 오류가 생겼어요. 잠시 후 다시 시도해 주세요."),
  NOT_GROUP_MEMBER(HttpStatus.FORBIDDEN, "그룹 멤버만 할 수 있어요."),
  OWNER_ONLY(HttpStatus.FORBIDDEN, "방장만 할 수 있어요."),
  INVALID_INVITE_CODE(HttpStatus.NOT_FOUND, "초대 코드를 찾을 수 없어요."),
  ARRIVE_TOO_FAR(HttpStatus.BAD_REQUEST, "약속 장소에서 너무 멀리 있어요."),
  INVALID_STATE(HttpStatus.CONFLICT, "지금은 할 수 없는 동작이에요."),
  MEETING_NOT_OPEN(HttpStatus.CONFLICT, "아직 출발/도착을 누를 수 없는 시간이에요."),
  EXCUSE_DEADLINE_PASSED(HttpStatus.CONFLICT, "약속 24시간 전까지만 빠질 수 있어요."),
  EXCUSE_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "빠지기 신청을 찾을 수 없어요."),
  FINE_LEDGER_NOT_FOUND(HttpStatus.NOT_FOUND, "벌금 기록을 찾을 수 없어요."),
  ALREADY_WAIVED(HttpStatus.CONFLICT, "이미 면제된 벌금이에요."),
  WAIVE_EXCEEDS_BALANCE(HttpStatus.CONFLICT, "이미 납부한 벌금은 면제할 수 없어요."),
  PAYMENT_EXCEEDS_BALANCE(HttpStatus.CONFLICT, "남은 벌금보다 많이 납부할 수 없어요."),
  EXCUSE_ALREADY_REQUESTED(HttpStatus.CONFLICT, "이미 빠지기를 신청했어요. 방장의 처리를 기다려 주세요."),
  ALREADY_MEMBER(HttpStatus.CONFLICT, "이미 참여한 그룹이에요."),
  GROUP_HAS_ONGOING_MEETING(
      HttpStatus.CONFLICT, "진행 중인 약속이 있어서 그룹을 삭제할 수 없어요. 약속이 끝난 뒤에 삭제해 주세요."),
  GROUP_NOT_FOUND(HttpStatus.NOT_FOUND, "그룹을 찾을 수 없어요."),
  MEETING_NOT_FOUND(HttpStatus.NOT_FOUND, "약속을 찾을 수 없어요."),
  MEETING_TIME_IN_PAST(HttpStatus.BAD_REQUEST, "약속 시간은 지금 이후로 정해 주세요."),
  NO_MEETING_IN_PERIOD(HttpStatus.BAD_REQUEST, "기간 안에 고른 요일의 약속이 없어요. 기간이나 요일을 바꿔 주세요."),
  CONCURRENT_UPDATE(HttpStatus.CONFLICT, "다른 요청과 동시에 바뀌었어요. 다시 시도해 주세요."),
  IDEMPOTENCY_KEY_INVALID(
      HttpStatus.BAD_REQUEST, "Idempotency-Key 는 영문, 숫자, -, _ 로 1~64자여야 해요."),
  IDEMPOTENCY_REQUEST_IN_PROGRESS(
      HttpStatus.CONFLICT, "같은 요청을 처리하고 있어요. 잠시 후 다시 시도해 주세요."),
  IDEMPOTENCY_KEY_REUSED(
      HttpStatus.UNPROCESSABLE_CONTENT, "같은 Idempotency-Key 로 다른 요청을 보냈어요. 새 키로 보내 주세요."),
  IDEMPOTENCY_BODY_TOO_LARGE(
      HttpStatus.CONTENT_TOO_LARGE, "Idempotency-Key 를 붙인 요청의 본문은 64KB 를 넘을 수 없어요."),
  IDEMPOTENCY_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "지금은 요청을 처리할 수 없어요. 잠시 후 다시 시도해 주세요."),
  PLACE_SEARCH_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "지금은 장소를 검색할 수 없어요. 잠시 후 다시 시도해 주세요."),
  INVITE_CODE_EXPIRED(HttpStatus.BAD_REQUEST, "만료된 초대 코드예요. 새 코드를 받아 주세요."),
  OWNER_CANNOT_LEAVE(HttpStatus.CONFLICT, "방장은 그룹을 나갈 수 없어요. 그룹을 삭제해 주세요.");

  private final HttpStatus status;
  private final String message;
}
