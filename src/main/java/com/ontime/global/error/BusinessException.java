package com.ontime.global.error;

import lombok.Getter;

@Getter
public class BusinessException extends RuntimeException {
  private final ErrorCode errorCode;

  public BusinessException(ErrorCode errorCode) {
    super(errorCode.getMessage());
    this.errorCode = errorCode;
  }

  /**
   * 기본 메시지 대신 더 구체적인 안내 문구로 응답할 때 쓴다. {@code message} 는 응답의 {@code message} 로 그대로 나가므로
   * 사용자에게 보여줄 해요체 한국어 문구만 넣는다. 예외 원문, SQL 같은 내부 정보는 넣지 않는다.
   */
  public BusinessException(ErrorCode errorCode, String message) {
    super(message);
    this.errorCode = errorCode;
  }
}
