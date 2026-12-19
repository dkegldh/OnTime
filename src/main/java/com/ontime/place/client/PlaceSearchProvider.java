package com.ontime.place.client;

import com.ontime.place.dto.PlaceResponse;
import java.util.List;

/**
 * 외부 장소 검색 제공자. 제공자를 바꿔도(도로명주소 API, 자체 검색 서버 등) 이 인터페이스 뒤에서만 바뀌고 API 응답과 프론트는 그대로다.
 */
public interface PlaceSearchProvider {

  /**
   * 검색어로 장소를 찾는다. 결과가 없으면 빈 목록이다.
   *
   * @throws com.ontime.global.error.BusinessException {@code PLACE_SEARCH_UNAVAILABLE}: 외부 검색 실패, 시간 초과, 요청
   *     대기 초과
   */
  List<PlaceResponse> search(String query, int limit);

  /** 검색 결과와 함께 표시할 출처 문구. */
  String attribution();
}
