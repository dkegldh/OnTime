package com.ontime.place.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;

import com.ontime.place.config.PlaceSearchProperties;
import com.ontime.place.dto.PlaceResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/** 실제 Redis 로 재현하기 어려운 쓰기 실패만 본다. 읽기·TTL·깨진 값은 {@code PlaceSearchApiTest}. */
class PlaceSearchCacheTest {

  @Test
  @DisplayName("결과를 캐시에 쓰다 Redis 가 실패해도 예외를 올리지 않는다 (이미 받은 결과는 응답한다)")
  @SuppressWarnings("unchecked")
  void put_redisFailure_swallowed() {
    // given
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    ValueOperations<String, String> values = mock(ValueOperations.class);
    given(redis.opsForValue()).willReturn(values);
    willThrow(new RedisConnectionFailureException("down"))
        .given(values)
        .set(anyString(), anyString(), any(Duration.class));
    PlaceSearchCache cache =
        new PlaceSearchCache(
            redis,
            JsonMapper.builder().build(),
            new PlaceSearchProperties(Duration.ofHours(24), null));

    // when, then
    assertThatCode(
            () -> cache.put("강남역", List.of(new PlaceResponse("강남역", null, 37.5, 127.0))))
        .doesNotThrowAnyException();
  }
}
