package com.ontime.global.auth.dto;

import com.ontime.global.auth.jwt.AccessToken;

/** 서비스가 발급한 토큰 묶음. 리프레시 토큰은 응답 본문이 아니라 쿠키로 내보낸다. */
public record IssuedTokens(AccessToken accessToken, String refreshToken) {}
