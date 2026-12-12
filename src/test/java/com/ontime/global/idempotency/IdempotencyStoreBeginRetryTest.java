package com.ontime.global.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/** {@code SET NX} 가 실패한 뒤 값을 읽는 사이 키가 사라지는 경쟁. 실제 Redis 로는 재현할 수 없어 mock 으로 만든다. */
class IdempotencyStoreBeginRetryTest {

  private static final String KEY = "idempotency:1:POST:/api/v1/meeting-groups:k";

  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final IdempotencyStore store = new IdempotencyStore(redis, JsonMapper.builder().build());

  @BeforeEach
  void setUp() {
    given(redis.opsForValue()).willReturn(values);
  }

  @Test
  @DisplayName("SET NX 가 실패하고 읽는 사이 키가 사라졌으면 다시 걸어 claim 을 받는다")
  void begin_keyVanishedBetweenSetAndGet_retriesAndClaims() {
    // given
    given(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).willReturn(false, true);
    given(values.get(KEY)).willReturn(null);

    // when
    IdempotencyStore.Begin begin = store.begin(KEY, "hash");

    // then
    assertThat(begin.claim()).isNotNull();
    verify(values, times(2)).setIfAbsent(eq(KEY), anyString(), any(Duration.class));
  }

  @Test
  @DisplayName("세 번 모두 걸지도 읽지도 못하면 같은 요청 해시의 처리 중으로 본다 (500 으로 끝내지 않는다)")
  void begin_keyVanishesThreeTimes_treatedAsInProgress() {
    // given
    given(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).willReturn(false);
    given(values.get(KEY)).willReturn(null);

    // when
    IdempotencyStore.Begin begin = store.begin(KEY, "hash");

    // then
    assertThat(begin.claim()).isNull();
    assertThat(begin.existing().isCompleted()).isFalse();
    assertThat(begin.existing().requestHash()).isEqualTo("hash");
    verify(values, times(3)).setIfAbsent(eq(KEY), anyString(), any(Duration.class));
  }
}
