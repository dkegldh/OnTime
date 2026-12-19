package com.ontime.place.service;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.place.client.PlaceSearchProvider;
import com.ontime.place.dto.PlaceResponse;
import com.ontime.place.dto.PlaceSearchResponse;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 장소 검색. 같은 검색어는 캐시에서, 처음 보는 검색어는 외부 제공자에서 찾는다.
 *
 * <p>DB 를 쓰지 않고 Redis 와 외부 API 만 쓰므로 {@code @Transactional} 을 붙이지 않는다. (붙이면 외부 API 를 기다리는 동안 쓰지
 * 않는 DB 커넥션을 잡는다)
 *
 * <ul>
 *   <li>검색어는 앞뒤 공백을 지우고 안쪽의 연속 공백을 한 칸으로 줄인 뒤 1~100자(이모지 1개 = 1자)다. 어기면 {@code
 *       VALIDATION_FAILED}.
 *   <li>제공자에는 항상 {@link #MAX_SIZE}개를 요청해 캐시하고, 응답에서 {@code size} 개로 자른다. 같은 검색어를 다른 {@code size}
 *       로 불러도 다시 부르지 않는다.
 *   <li>Redis 를 쓸 수 없으면 캐시도 호출 제한도 쓸 수 없으므로 {@code PLACE_SEARCH_UNAVAILABLE} 로 거절한다.
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PlaceSearchService {

  public static final int MAX_SIZE = 10;
  public static final int MAX_QUERY_LENGTH = 100;

  private static final Pattern WHITESPACES = Pattern.compile("\\s+");

  private final PlaceSearchProvider provider;
  private final PlaceSearchCache cache;

  public PlaceSearchResponse search(String rawQuery, int size) {
    String query = normalize(rawQuery);
    List<PlaceResponse> places = cached(query).orElseGet(() -> fetch(query));
    List<PlaceResponse> items = places.size() > size ? places.subList(0, size) : places;
    return new PlaceSearchResponse(List.copyOf(items), provider.attribution());
  }

  static String normalize(String rawQuery) {
    String query = rawQuery == null ? "" : WHITESPACES.matcher(rawQuery.strip()).replaceAll(" ");
    int length = query.codePointCount(0, query.length());
    if (length < 1 || length > MAX_QUERY_LENGTH) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "검색어를 1~100자로 입력해 주세요.");
    }
    return query;
  }

  private Optional<List<PlaceResponse>> cached(String query) {
    try {
      return cache.get(query);
    } catch (DataAccessException e) {
      throw new BusinessException(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    }
  }

  private List<PlaceResponse> fetch(String query) {
    List<PlaceResponse> places = provider.search(query, MAX_SIZE);
    cache.put(query, places);
    return places;
  }
}
