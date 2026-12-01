package com.ontime.global.auth.jwt;

import java.time.Instant;

/** 발급한 액세스 토큰과 만료 시각(이 시각 정각부터 쓸 수 없음). */
public record AccessToken(String token, Instant expiresAt) {}
