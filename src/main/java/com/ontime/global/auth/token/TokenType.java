package com.ontime.global.auth.token;

/** 1회용 토큰 종류. 종류마다 Redis 키 공간을 나눠, 로그인 코드를 리프레시 토큰으로 쓰는 식의 혼용을 막는다. */
public enum TokenType {
  LOGIN_CODE("auth:login-code:"),
  REFRESH_TOKEN("auth:refresh-token:");

  private final String keyPrefix;

  TokenType(String keyPrefix) {
    this.keyPrefix = keyPrefix;
  }

  String keyPrefix() {
    return keyPrefix;
  }
}
