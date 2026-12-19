package com.ontime.place.service;

import com.ontime.place.config.PlaceSearchProperties;
import com.ontime.place.dto.PlaceResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 검색어별 장소 검색 결과를 Redis 에 {@code cacheTtl} 동안 보관한다. 키는 {@code place-search:result:{검색어}} 이고, 값은 결과
 * 목록(최대 {@link PlaceSearchService#MAX_SIZE}개) JSON 이다. 결과가 없는 검색어도 빈 목록으로 보관해 다시 부르지 않는다.
 *
 * <p>읽기에서 Redis 를 쓸 수 없으면 예외를 그대로 올린다(서비스가 거절한다). 저장된 값을 읽을 수 없으면 없는 것으로 본다. 쓰기
 * 실패는 결과를 이미 받았으므로 로그만 남긴다.
 */
@Slf4j
@Component
public class PlaceSearchCache {

  static final String KEY_PREFIX = "place-search:result:";

  private static final TypeReference<List<PlaceResponse>> PLACES = new TypeReference<>() {};

  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;
  private final Duration ttl;

  public PlaceSearchCache(
      StringRedisTemplate redis, ObjectMapper objectMapper, PlaceSearchProperties properties) {
    this.redis = redis;
    this.objectMapper = objectMapper;
    this.ttl = properties.cacheTtl();
  }

  static String keyOf(String query) {
    return KEY_PREFIX + query;
  }

  /**
   * @throws DataAccessException Redis 를 쓸 수 없음
   */
  public Optional<List<PlaceResponse>> get(String query) {
    String stored = redis.opsForValue().get(keyOf(query));
    if (stored == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(List.copyOf(objectMapper.readValue(stored, PLACES)));
    } catch (JacksonException e) {
      log.warn("장소 검색 캐시 값을 읽을 수 없어 다시 검색합니다: {}", e.getOriginalMessage());
      return Optional.empty();
    }
  }

  public void put(String query, List<PlaceResponse> places) {
    try {
      redis.opsForValue().set(keyOf(query), objectMapper.writeValueAsString(places), ttl);
    } catch (DataAccessException e) {
      log.warn("장소 검색 결과를 캐시에 저장하지 못했습니다: {}", e.toString());
    }
  }
}
