package com.ontime.global.auth.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 실제 Redis 에서 1회용 토큰 저장 형식(해시 키, TTL)과 종류 분리를 본다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OneTimeTokenStoreTest {

  @Autowired private OneTimeTokenStore store;
  @Autowired private StringRedisTemplate redis;

  @BeforeEach
  void setUp() {
    redis.getConnectionFactory().getConnection().serverCommands().flushAll();
  }

  @Test
  @DisplayName("토큰은 43자 base64url 이고, Redis 에는 원문이 아니라 SHA-256 해시 키로 사용자 id를 저장한다")
  void issue_storesHashedKeyNotRawToken() {
    // when
    String token = store.issue(TokenType.REFRESH_TOKEN, 42L, Duration.ofDays(14));

    // then
    assertThat(token).matches("[A-Za-z0-9_-]{43}");
    String key = OneTimeTokenStore.keyOf(TokenType.REFRESH_TOKEN, token);
    assertThat(redis.keys("*")).containsExactly(key);
    assertThat(key)
        .startsWith("auth:refresh-token:")
        .doesNotContain(token)
        .matches("auth:refresh-token:[0-9a-f]{64}");
    assertThat(redis.opsForValue().get(key)).isEqualTo("42");
  }

  @Test
  @DisplayName("저장 키는 종류 접두사 + SHA-256(토큰) 소문자 hex 다 (손으로 계산한 abc 의 해시)")
  void keyOf_knownToken_prefixPlusSha256Hex() {
    assertThat(OneTimeTokenStore.keyOf(TokenType.REFRESH_TOKEN, "abc"))
        .isEqualTo(
            "auth:refresh-token:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    assertThat(OneTimeTokenStore.keyOf(TokenType.LOGIN_CODE, "abc"))
        .isEqualTo(
            "auth:login-code:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @Test
  @DisplayName("발급할 때마다 다른 토큰이다")
  void issue_twice_differentTokens() {
    // when
    String first = store.issue(TokenType.LOGIN_CODE, 1L, Duration.ofSeconds(60));
    String second = store.issue(TokenType.LOGIN_CODE, 1L, Duration.ofSeconds(60));

    // then
    assertThat(first).isNotEqualTo(second);
    assertThat(redis.keys("auth:login-code:*")).hasSize(2);
  }

  @Test
  @DisplayName("한 종류로 발급한 토큰은 다른 종류로 꺼낼 수 없다 (로그인 코드를 리프레시 토큰으로 못 씀)")
  void consume_otherType_empty() {
    // given
    String code = store.issue(TokenType.LOGIN_CODE, 1L, Duration.ofSeconds(60));

    // when, then
    assertThat(store.consume(TokenType.REFRESH_TOKEN, code)).isEmpty();
    assertThat(store.consume(TokenType.LOGIN_CODE, code)).contains(1L);
  }

  @Test
  @DisplayName("꺼낸 토큰은 지워져 두 번 꺼낼 수 없다")
  void consume_twice_secondEmpty() {
    // given
    String token = store.issue(TokenType.REFRESH_TOKEN, 5L, Duration.ofDays(14));

    // when
    Optional<Long> first = store.consume(TokenType.REFRESH_TOKEN, token);
    Optional<Long> second = store.consume(TokenType.REFRESH_TOKEN, token);

    // then
    assertThat(first).contains(5L);
    assertThat(second).isEmpty();
    assertThat(redis.keys("*")).isEmpty();
  }
}
