package com.ontime.place.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * 장소 검색 결과 하나.
 *
 * @param name 장소 이름. 제공자가 이름을 주지 않으면 주소의 첫 부분
 * @param address 한국식 순서의 짧은 주소(예: "서울특별시 강남구 강남대로"). 제공자가 주소를 주지 않으면 null
 * @param latitude WGS84 위도
 * @param longitude WGS84 경도
 */
public record PlaceResponse(
    @Schema(example = "강남역") String name,
    @Schema(example = "서울특별시 강남구 강남대로") @Nullable String address,
    @Schema(example = "37.4979") double latitude,
    @Schema(example = "127.0276") double longitude) {}
