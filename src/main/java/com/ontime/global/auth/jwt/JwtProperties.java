package com.ontime.global.auth.jwt;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 토큰 설정 ({@code jwt.*}).
 *
 * @param secret HS256 서명 키. UTF-8 32바이트(256비트) 이상. 환경 변수 {@code JWT_SECRET_KEY} 로 받는다.
 * @param accessTokenValidity 액세스 토큰 유효기간
 * @param refreshTokenValidity 리프레시 토큰 유효기간 (Redis TTL, 쿠키 Max-Age)
 * @param refreshCookieSecure 리프레시 토큰 쿠키의 Secure 속성. https 가 아닌 로컬만 false
 */
@ConfigurationProperties("jwt")
public record JwtProperties(
    String secret,
    Duration accessTokenValidity,
    Duration refreshTokenValidity,
    boolean refreshCookieSecure) {}
