package com.ontime.place.controller;

import com.ontime.global.auth.LoginUser;
import com.ontime.place.dto.PlaceSearchResponse;
import com.ontime.place.service.PlaceSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Place", description = "장소 검색")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/places")
public class PlaceController {

  private final PlaceSearchService placeSearchService;

  @Operation(
      summary = "장소 검색",
      description =
          "OpenStreetMap 검색(Nominatim)으로 국내 장소를 찾는다. 결과가 없으면 빈 items."
              + " 응답의 attribution 을 검색 결과 근처에 그대로 표시해야 한다."
              + " 글자를 칠 때마다 부르지 말고 검색 버튼·엔터에서만 부른다(Nominatim 정책상 자동완성 금지)."
              + " 외부 검색 실패·시간 초과, 요청이 몰려 2초 넘게 기다려야 할 때는 503 PLACE_SEARCH_UNAVAILABLE.")
  @GetMapping
  public PlaceSearchResponse search(
      @LoginUser Long userId,
      @Parameter(description = "검색어. 앞뒤 공백을 지운 뒤 1~100자") @RequestParam String query,
      @Parameter(description = "결과 개수 1~10") @RequestParam(defaultValue = "10") @Min(1) @Max(10)
          int size) {
    return placeSearchService.search(query, size);
  }
}
