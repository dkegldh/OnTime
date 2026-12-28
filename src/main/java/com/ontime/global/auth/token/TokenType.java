package com.ontime.global.auth.token;

/** 1회용 토큰 종류. 종류마다 Redis 키 공간을 나눠, 로그인 코드를 리프레시 토큰으로 쓰는 식의 혼용을 막는다. */
public enum TokenType {
  LOGIN_CODE("auth:login-code:"),
  /** 키 접두사만 쓴다. 리프레시 토큰은 세션과 유예 기록이 필요해 {@link RefreshTokenStore} 가 보관한다. */
  REFRESH_TOKEN("auth:refresh-token:"),
  /** 회차 실시간 상태(SSE) 연결용. 회차 id 를 범위로 붙여 다른 회차에는 쓸 수 없다. */
  MEETING_EVENT_TICKET("meeting:event-ticket:");

  private final String keyPrefix;

  TokenType(String keyPrefix) {
    this.keyPrefix = keyPrefix;
  }

  String keyPrefix() {
    return keyPrefix;
  }
}
