package com.ontime.global.auth.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.token.RefreshTokenStore.TokenUse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 실제 Redis 에서 리프레시 토큰 저장 형식(지금 토큰, 유예 기록, 세션)을 본다. 유예·로그아웃 규칙은 AuthTokenServiceTest 가 본다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class RefreshTokenStoreTest {

  private static final Duration VALIDITY = Duration.ofDays(14);
  private static final Duration GRACE = Duration.ofSeconds(20);
  private static final Instant NOW = Instant.parse("2026-11-25T03:00:00Z");

  @Autowired private RefreshTokenStore store;
  @Autowired private StringRedisTemplate redis;

  @BeforeEach
  void setUp() {
    redis.getConnectionFactory().getConnection().serverCommands().flushAll();
  }

  @Test
  @DisplayName("지금 토큰을 쓰면 주인과 세션을 돌려주고(바꾼 시각 없음), 지금 토큰 키는 지워진다")
  void use_currentToken_returnsOwnerAndRemovesCurrentKey() {
    // given
    String token = store.issueForNewSession(42L, VALIDITY);

    // when
    Optional<TokenUse> use = store.use(token, NOW, GRACE);

    // then
    assertThat(use).hasValueSatisfying(found -> {
      assertThat(found.userId()).isEqualTo(42L);
      assertThat(found.rotatedAt()).isNull();
      assertThat(store.isSessionActive(found.sessionId())).isTrue();
    });
    assertThat(redis.hasKey(RefreshTokenStore.currentKey(token))).isFalse();
  }

  @Test
  @DisplayName("한 번 쓴 토큰을 다시 쓰면 같은 세션과 처음 바꾼 시각을 돌려준다(두 번째 시각이 아님)")
  void use_usedToken_returnsFirstRotationTime() {
    // given
    String token = store.issueForNewSession(42L, VALIDITY);
    String sessionId = store.use(token, NOW, GRACE).orElseThrow().sessionId();

    // when
    Optional<TokenUse> again = store.use(token, NOW.plusSeconds(5), GRACE);

    // then
    assertThat(again).contains(new TokenUse(42L, sessionId, NOW));
  }

  @Test
  @DisplayName("발급하지 않은 토큰, 빈 값, null 은 empty 이고 아무 키도 만들지 않는다")
  void use_unknownToken_emptyWithoutWrites() {
    assertThat(store.use("unknown", NOW, GRACE)).isEmpty();
    assertThat(store.use("", NOW, GRACE)).isEmpty();
    assertThat(store.use(null, NOW, GRACE)).isEmpty();
    assertThat(redis.keys("*")).isEmpty();
  }

  @Test
  @DisplayName("세션 없이 사용자 id 만 저장된 이전 형식 값은 모르는 토큰으로 본다")
  void use_legacyValueWithoutSession_empty() {
    // given
    redis.opsForValue().set(RefreshTokenStore.currentKey("legacy"), "42", VALIDITY);

    // when, then: 두 번째에 유예 기록을 지금 토큰으로 잘못 읽지 않는다
    assertThat(store.use("legacy", NOW, GRACE)).isEmpty();
    assertThat(store.use("legacy", NOW, GRACE)).isEmpty();
    assertThat(redis.keys(RefreshTokenStore.USED_PREFIX + "*")).isEmpty();
  }

  @Test
  @DisplayName("사용자 id 나 바꾼 시각이 숫자가 아닌 손상된 값은 예외 없이 모르는 토큰으로 본다")
  void use_corruptedValue_empty() {
    // given
    redis.opsForValue().set(RefreshTokenStore.currentKey("bad-user"), "abc:session", VALIDITY);
    String badTimeKey = RefreshTokenStore.currentKey("bad-time");
    String badTimeHash = badTimeKey.substring(badTimeKey.lastIndexOf(':') + 1);
    redis.opsForValue().set(RefreshTokenStore.USED_PREFIX + badTimeHash, "42:session:abc", GRACE);

    // when, then: 지금 토큰 경로, 그 뒤 스크립트가 만든 유예 기록 경로, 시각이 숫자가 아닌 유예 기록 경로
    assertThat(store.use("bad-user", NOW, GRACE)).isEmpty();
    assertThat(store.use("bad-user", NOW, GRACE)).isEmpty();
    assertThat(store.use("bad-time", NOW, GRACE)).isEmpty();
  }

  @Test
  @DisplayName("로그아웃한 세션에 발급한 토큰은 세션 유효기간을 되살리지 않는다")
  void issue_afterSessionRevoked_sessionStaysInactive() {
    // given
    String token = store.issueForNewSession(42L, VALIDITY);
    String sessionId = store.use(token, NOW, GRACE).orElseThrow().sessionId();
    store.revokeSession(token);

    // when
    store.issue(42L, sessionId, VALIDITY);

    // then
    assertThat(store.isSessionActive(sessionId)).isFalse();
  }

  @Test
  @DisplayName("모르는 토큰으로 세션을 끝내도 다른 세션은 그대로다")
  void revokeSession_unknownToken_otherSessionUnaffected() {
    // given
    String token = store.issueForNewSession(42L, VALIDITY);

    // when
    store.revokeSession("unknown");
    store.revokeSession(null);

    // then
    assertThat(store.use(token, NOW, GRACE)).isPresent();
  }
}
