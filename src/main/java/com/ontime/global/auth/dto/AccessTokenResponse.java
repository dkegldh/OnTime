package com.ontime.global.auth.dto;

import java.time.Instant;

/** 액세스 토큰과 만료 시각(이 시각 정각부터 쓸 수 없음). 리프레시 토큰은 HttpOnly 쿠키로 내보낸다. */
public record AccessTokenResponse(String accessToken, Instant accessTokenExpiresAt) {

  public static AccessTokenResponse from(IssuedTokens tokens) {
    return new AccessTokenResponse(
        tokens.accessToken().token(), tokens.accessToken().expiresAt());
  }
}
