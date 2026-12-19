package com.ontime.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.place.client.PlaceSearchProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;

/** 실제 Redis 로 재현하기 어려운 Redis 장애만 본다. 나머지 동작은 {@code PlaceSearchApiTest}. */
@ExtendWith(MockitoExtension.class)
class PlaceSearchServiceTest {

  @Mock private PlaceSearchProvider provider;
  @Mock private PlaceSearchCache cache;
  @InjectMocks private PlaceSearchService service;

  @Test
  @DisplayName("캐시를 읽을 때 Redis 를 쓸 수 없으면 외부 검색을 부르지 않고 503 PLACE_SEARCH_UNAVAILABLE 이다")
  void search_redisDown_unavailableWithoutProviderCall() {
    // given
    given(cache.get(anyString())).willThrow(new RedisConnectionFailureException("down"));

    // when, then
    assertThatThrownBy(() -> service.search("강남역", 10))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    verify(provider, never()).search(anyString(), anyInt());
    verify(cache, never()).put(anyString(), any());
  }

  @Test
  @DisplayName("검색어 정규화: 앞뒤 공백을 지우고 안쪽 연속 공백(탭, 줄바꿈 포함)을 한 칸으로 줄인다")
  void normalize_collapsesWhitespace() {
    assertThat(PlaceSearchService.normalize("  스타벅스 \t\n 강남점  ")).isEqualTo("스타벅스 강남점");
  }
}
