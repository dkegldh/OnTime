package com.ontime.place.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 장소 검색 응답.
 *
 * @param items 검색 결과. 없으면 빈 목록
 * @param attribution 검색 제공자의 출처 문구. 프론트는 이 값을 그대로 검색 결과 근처에 표시한다
 */
public record PlaceSearchResponse(
    List<PlaceResponse> items,
    @Schema(example = "© OpenStreetMap contributors") String attribution) {}
