package com.ontime.global.auth.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class JwtProviderTest {

  /** 정확히 32바이트(256비트). */
  private static final String SECRET = "0123456789abcdef0123456789abcdef";

  private static final String OTHER_SECRET = "fedcba9876543210fedcba9876543210";

  /** 발급 시각. 초 아래 0.7초가 있어 내림 동작을 본다. */
  private static final Instant ISSUED = Instant.parse("2026-11-25T03:00:00.700Z");

  /** 손으로 계산한 만료 시각: 03:00:00(초로 내림) + 30분. */
  private static final Instant EXPIRES = Instant.parse("2026-11-25T03:30:00Z");

  private static JwtProvider providerAt(Instant now, String secret) {
    return new JwtProvider(
        new JwtProperties(secret, Duration.ofMinutes(30), Duration.ofDays(14), true),
        Clock.fixed(now, ZoneOffset.UTC));
  }

  private static JwtProvider providerAt(Instant now) {
    return providerAt(now, SECRET);
  }

  private static void assertUnauthorized(JwtProvider provider, String token) {
    assertThatThrownBy(() -> provider.verify(token))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.UNAUTHORIZED);
  }

  @Test
  @DisplayName("만료 시각은 발급 시각을 초로 내림한 뒤 30분이다 (토큰 안의 exp 와 같음)")
  void issue_expiresThirtyMinutesAfterIssuedSecond() {
    // when
    AccessToken token = providerAt(ISSUED).issue(42L);

    // then
    assertThat(token.expiresAt()).isEqualTo(EXPIRES);
    Date exp =
        Jwts.parser()
            .verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
            .clock(() -> Date.from(ISSUED))
            .build()
            .parseSignedClaims(token.token())
            .getPayload()
            .getExpiration();
    assertThat(exp.toInstant()).isEqualTo(EXPIRES);
  }

  @Test
  @DisplayName("만료 1초 전에는 토큰의 사용자 id를 돌려준다")
  void verify_oneSecondBeforeExpiry_returnsUserId() {
    // given
    String token = providerAt(ISSUED).issue(42L).token();

    // when
    Long userId = providerAt(EXPIRES.minusSeconds(1)).verify(token);

    // then
    assertThat(userId).isEqualTo(42L);
  }

  @Test
  @DisplayName("만료 시각 정각부터 거절한다 (jjwt 기본은 정각을 통과시킴)")
  void verify_atExpiry_rejected() {
    // given
    String token = providerAt(ISSUED).issue(42L).token();

    // when, then
    assertUnauthorized(providerAt(EXPIRES), token);
  }

  @Test
  @DisplayName("만료 1초 뒤에는 거절한다")
  void verify_oneSecondAfterExpiry_rejected() {
    // given
    String token = providerAt(ISSUED).issue(42L).token();

    // when, then
    assertUnauthorized(providerAt(EXPIRES.plusSeconds(1)), token);
  }

  @Test
  @DisplayName("다른 키로 서명한 토큰은 거절한다")
  void verify_signedWithOtherKey_rejected() {
    // given
    String token = providerAt(ISSUED, OTHER_SECRET).issue(42L).token();

    // when, then
    assertUnauthorized(providerAt(ISSUED), token);
  }

  @Test
  @DisplayName("본문(sub)을 바꾼 토큰은 서명이 맞지 않아 거절한다")
  void verify_tamperedPayload_rejected() {
    // given: 42번 토큰의 서명에 99번 사용자 본문을 붙인다
    String original = providerAt(ISSUED).issue(42L).token();
    String other = providerAt(ISSUED).issue(99L).token();
    String[] o = original.split("\\.");
    String[] t = other.split("\\.");
    String tampered = o[0] + "." + t[1] + "." + o[2];

    // when, then
    assertUnauthorized(providerAt(ISSUED), tampered);
  }

  @Test
  @DisplayName("서명 없는 토큰(alg=none)은 거절한다")
  void verify_unsignedToken_rejected() {
    // given
    String unsigned =
        Jwts.builder()
            .subject("42")
            .expiration(Date.from(EXPIRES))
            .compact();

    // when, then
    assertUnauthorized(providerAt(ISSUED), unsigned);
  }

  @Test
  @DisplayName("JWT 형식이 아니면 거절한다")
  void verify_malformed_rejected() {
    // when, then
    assertUnauthorized(providerAt(ISSUED), "not-a-jwt");
  }

  @Test
  @DisplayName("토큰이 null 이면 500 이 아니라 UNAUTHORIZED 로 거절한다")
  void verify_null_rejected() {
    // when, then
    assertUnauthorized(providerAt(ISSUED), null);
  }

  @Test
  @DisplayName("토큰이 빈 문자열이면 UNAUTHORIZED 로 거절한다")
  void verify_empty_rejected() {
    // when, then
    assertUnauthorized(providerAt(ISSUED), "");
  }

  @Test
  @DisplayName("subject 가 숫자가 아니면 거절한다")
  void verify_nonNumericSubject_rejected() {
    // given: 같은 키로 서명했지만 sub 가 숫자가 아니다
    String token =
        Jwts.builder()
            .subject("abc")
            .expiration(Date.from(EXPIRES))
            .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
            .compact();

    // when, then
    assertUnauthorized(providerAt(ISSUED), token);
  }

  @Test
  @DisplayName("exp 가 없는 토큰은 거절한다")
  void verify_withoutExpiration_rejected() {
    // given
    String token =
        Jwts.builder()
            .subject("42")
            .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
            .compact();

    // when, then
    assertUnauthorized(providerAt(ISSUED), token);
  }

  @Test
  @DisplayName("비밀키가 31바이트면 시작할 수 없다")
  void construct_secretOf31Bytes_rejected() {
    // when, then
    assertThatThrownBy(() -> providerAt(ISSUED, "a".repeat(31)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JWT_SECRET_KEY");
  }

  @Test
  @DisplayName("비밀키가 정확히 32바이트면 시작할 수 있다")
  void construct_secretOf32Bytes_accepted() {
    // when
    JwtProvider provider = providerAt(ISSUED, "a".repeat(32));

    // then
    assertThat(provider.verify(provider.issue(1L).token())).isEqualTo(1L);
  }

  @Test
  @DisplayName("환경 변수가 없어 자리표시자 문자열이 그대로 들어오면 시작할 수 없다")
  void construct_unresolvedPlaceholder_rejected() {
    // when, then: "${JWT_SECRET_KEY}" 는 17바이트
    assertThatThrownBy(() -> providerAt(ISSUED, "${JWT_SECRET_KEY}"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JWT_SECRET_KEY");
  }

  @Test
  @DisplayName("비밀키가 null 이면 시작할 수 없다")
  void construct_nullSecret_rejected() {
    // when, then
    assertThatThrownBy(() -> providerAt(ISSUED, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JWT_SECRET_KEY");
  }
}
