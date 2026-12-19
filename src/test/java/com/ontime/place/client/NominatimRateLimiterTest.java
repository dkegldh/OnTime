package com.ontime.place.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.place.config.PlaceSearchProperties;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 실제 Redis 에서 서버 전체 호출 간격(1초)과 최대 대기(2초)를 본다. 기다림은 실제로 자지 않고 기록만 한다. 시각은 {@link MutableClock}
 * 으로 옮긴다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class NominatimRateLimiterTest {

  private static final Instant NOW = MutableClockConfig.NOW;

  @Autowired private StringRedisTemplate redis;
  @Autowired private MutableClock mutableClock;
  @Autowired private java.time.Clock clock;
  @Autowired private PlaceSearchProperties properties;

  private final List<Duration> sleeps = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    redis.getConnectionFactory().getConnection().serverCommands().flushAll();
    mutableClock.setInstant(NOW);
    sleeps.clear();
  }

  private NominatimRateLimiter limiter() {
    return new NominatimRateLimiter(redis, clock, sleeps::add, properties);
  }

  @Test
  @DisplayName("앞 요청이 없으면 기다리지 않는다")
  void acquire_first_noWait() {
    // when
    limiter().acquire();

    // then
    assertThat(sleeps).isEmpty();
  }

  @Test
  @DisplayName("같은 순간에 이어 온 요청은 1초, 2초 뒤 순서를 받는다 (정확히 2초 기다리는 것은 허용)")
  void acquire_sameInstant_waitsOneThenTwoSeconds() {
    // given
    NominatimRateLimiter limiter = limiter();

    // when
    limiter.acquire();
    limiter.acquire();
    limiter.acquire();

    // then
    assertThat(sleeps).containsExactly(Duration.ofMillis(1000), Duration.ofMillis(2000));
  }

  @Test
  @DisplayName("2초 넘게 기다려야 하면 503 PLACE_SEARCH_UNAVAILABLE 이고, 순서를 잡지 않는다")
  void acquire_waitOverMax_rejectedWithoutReserving() {
    // given: 지금 + 3초까지 순서가 찼다
    NominatimRateLimiter limiter = limiter();
    limiter.acquire();
    limiter.acquire();
    limiter.acquire();
    sleeps.clear();

    // when, then
    assertThatThrownBy(limiter::acquire)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    assertThat(sleeps).isEmpty();
    assertThat(redis.opsForValue().get(NominatimRateLimiter.KEY))
        .isEqualTo(String.valueOf(NOW.plusSeconds(3).toEpochMilli()));

    // and: 1초 지나면 정확히 2초 남아 다시 받는다 (거절이 순서를 잡았다면 3초가 남아 또 거절)
    mutableClock.setInstant(NOW.plusMillis(1000));
    limiter.acquire();
    assertThat(sleeps).containsExactly(Duration.ofMillis(2000));
  }

  @Test
  @DisplayName("다음 순서 1ms 전에 온 요청은 1ms 기다린다")
  void acquire_oneMsBeforeSlot_waitsOneMs() {
    // given: 다음 순서 NOW + 1초
    NominatimRateLimiter limiter = limiter();
    limiter.acquire();
    mutableClock.setInstant(NOW.plusMillis(999));

    // when
    limiter.acquire();

    // then
    assertThat(sleeps).containsExactly(Duration.ofMillis(1));
  }

  @Test
  @DisplayName("다음 순서 정각에 온 요청은 기다리지 않고, 다음 순서는 그 정각 + 1초다")
  void acquire_atSlot_noWait() {
    // given: 다음 순서 NOW + 1초
    NominatimRateLimiter limiter = limiter();
    limiter.acquire();
    mutableClock.setInstant(NOW.plusMillis(1000));

    // when
    limiter.acquire();

    // then
    assertThat(sleeps).isEmpty();
    assertThat(redis.opsForValue().get(NominatimRateLimiter.KEY))
        .isEqualTo(String.valueOf(NOW.plusMillis(2000).toEpochMilli()));
  }

  @Test
  @DisplayName("저장된 순서가 이미 지났으면 기다리지 않고, 다음 순서는 지금 + 1초다 (지난 순서에 맞춰 당기지 않음)")
  void acquire_storedSlotInPast_noWaitAndNextIsNowPlusInterval() {
    // given: 3초 전 순서가 남아 있다 (TTL 이 지나기 전)
    redis
        .opsForValue()
        .set(NominatimRateLimiter.KEY, String.valueOf(NOW.minusSeconds(3).toEpochMilli()));

    // when
    limiter().acquire();

    // then
    assertThat(sleeps).isEmpty();
    assertThat(redis.opsForValue().get(NominatimRateLimiter.KEY))
        .isEqualTo(String.valueOf(NOW.plusMillis(1000).toEpochMilli()));
  }

  @Test
  @DisplayName("Redis 를 쓸 수 없으면 기다리지 않고 503 PLACE_SEARCH_UNAVAILABLE 이다 (fail-closed)")
  void acquire_redisFailure_unavailable() {
    // given
    // 엄격한 stub: 실제 호출 인자와 맞지 않으면 PotentialStubbingProblem 으로 실패한다 (null 반환 경로로 새지 않음)
    StringRedisTemplate brokenRedis =
        mock(StringRedisTemplate.class, withSettings().strictness(Strictness.STRICT_STUBS));
    given(brokenRedis.execute(any(RedisScript.class), anyList(), any(), any(), any()))
        .willThrow(new RedisConnectionFailureException("down"));
    NominatimRateLimiter limiter =
        new NominatimRateLimiter(brokenRedis, clock, sleeps::add, properties);

    // when, then
    assertThatThrownBy(limiter::acquire)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    assertThat(sleeps).isEmpty();
  }

  @Test
  @DisplayName("스크립트 결과가 없으면(null) 기다리지 않고 503 PLACE_SEARCH_UNAVAILABLE 이다")
  void acquire_scriptReturnsNull_unavailable() {
    // given
    StringRedisTemplate nullRedis =
        mock(StringRedisTemplate.class, withSettings().strictness(Strictness.STRICT_STUBS));
    given(nullRedis.execute(any(RedisScript.class), anyList(), any(), any(), any()))
        .willReturn(null);
    NominatimRateLimiter limiter =
        new NominatimRateLimiter(nullRedis, clock, sleeps::add, properties);

    // when, then
    assertThatThrownBy(limiter::acquire)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    assertThat(sleeps).isEmpty();
  }

  @Test
  @DisplayName("순서 키는 순서 + 간격이 지나면 Redis 에서 사라진다 (TTL)")
  void acquire_keyExpiresAfterSlotPlusInterval() {
    // given
    NominatimRateLimiter limiter = limiter();
    limiter.acquire();
    limiter.acquire();

    // when: 두 번째 순서 NOW + 1초, 키 값 NOW + 2초
    Long ttl = redis.getExpire(NominatimRateLimiter.KEY, TimeUnit.MILLISECONDS);

    // then
    assertThat(ttl).isBetween(1900L, 2000L);
  }

  @Test
  @DisplayName("다른 인스턴스(다른 limiter 객체)도 같은 Redis 순서를 나눠 쓴다")
  void acquire_twoInstances_shareSlots() {
    // when
    limiter().acquire();
    limiter().acquire();

    // then
    assertThat(sleeps).containsExactly(Duration.ofMillis(1000));
  }

  @Test
  @DisplayName("동시에 온 요청 3개는 0, 1, 2초로 서로 다른 순서를 받는다")
  void acquire_concurrent_distinctSlots() throws Exception {
    // given
    NominatimRateLimiter limiter = limiter();
    int threads = 3;
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<?>> futures = new java.util.ArrayList<>();
      for (int i = 0; i < threads; i++) {
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  limiter.acquire();
                  return null;
                }));
      }

      // when
      start.countDown();
      for (Future<?> future : futures) {
        future.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }

    // then: 기다리지 않은 요청 1개, 1초·2초 기다린 요청 각 1개
    assertThat(sleeps)
        .containsExactlyInAnyOrder(Duration.ofMillis(1000), Duration.ofMillis(2000));
  }

  @Test
  @DisplayName("기다리는 중 스레드가 끊기면 503 이고 끊김 표시를 되살린다")
  void acquire_interrupted_unavailableAndInterruptFlagRestored() {
    // given
    NominatimRateLimiter limiter =
        new NominatimRateLimiter(
            redis,
            clock,
            duration -> {
              throw new InterruptedException();
            },
            properties);
    limiter.acquire();

    // when, then
    try {
      assertThatThrownBy(limiter::acquire)
          .isInstanceOf(BusinessException.class)
          .extracting("errorCode")
          .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }
}
