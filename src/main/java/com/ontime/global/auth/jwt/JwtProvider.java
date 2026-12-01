package com.ontime.global.auth.jwt;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Component;

/**
 * 액세스 토큰(JWT, HS256)을 발급하고 검증한다. 시각은 주입받은 {@link Clock} 기준이다.
 *
 * <p>JWT 의 시각({@code iat}, {@code exp})은 초 단위라, 발급 시각을 초로 내림하고 그 기준으로 만료 시각을 정한다. 그래서 응답의
 * 만료 시각과 토큰 안의 {@code exp} 가 같다.
 */
@Component
public class JwtProvider {

  /** HS256 키 최소 길이(바이트). */
  static final int MIN_SECRET_BYTES = 32;

  private final SecretKey key;
  private final Duration validity;
  private final Clock clock;
  private final JwtParser parser;

  public JwtProvider(JwtProperties properties, Clock clock) {
    this.key = keyOf(properties.secret());
    this.validity = properties.accessTokenValidity();
    this.clock = clock;
    this.parser =
        Jwts.parser().verifyWith(key).clock(() -> Date.from(Instant.now(clock))).build();
  }

  private static SecretKey keyOf(String secret) {
    byte[] bytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
    // 환경 변수가 없으면 "${JWT_SECRET_KEY}" 문자열 그대로 들어와 길이 검사에서 걸린다.
    if (bytes.length < MIN_SECRET_BYTES) {
      throw new IllegalStateException(
          "jwt.secret(환경 변수 JWT_SECRET_KEY)은 UTF-8 " + MIN_SECRET_BYTES + "바이트 이상이어야 합니다.");
    }
    return Keys.hmacShaKeyFor(bytes);
  }

  public AccessToken issue(Long userId) {
    Instant issuedAt = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS);
    Instant expiresAt = issuedAt.plus(validity);
    String token =
        Jwts.builder()
            .subject(String.valueOf(userId))
            .issuedAt(Date.from(issuedAt))
            .expiration(Date.from(expiresAt))
            .signWith(key, Jwts.SIG.HS256)
            .compact();
    return new AccessToken(token, expiresAt);
  }

  /**
   * 토큰을 검증하고 사용자 id를 돌려준다. 서명이 틀리거나, 형식이 잘못됐거나, 만료 시각 정각 이후면 {@code UNAUTHORIZED}.
   *
   * <p>jjwt 는 만료 시각 "다음"부터 거절하므로(정각은 통과), 정각부터 거절하도록 만료를 한 번 더 본다.
   */
  public Long verify(String token) {
    Claims claims;
    try {
      claims = parser.parseSignedClaims(token).getPayload();
    } catch (JwtException | IllegalArgumentException e) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    Date expiration = claims.getExpiration();
    if (expiration == null || !Instant.now(clock).isBefore(expiration.toInstant())) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    try {
      return Long.valueOf(claims.getSubject());
    } catch (NumberFormatException e) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
  }
}
