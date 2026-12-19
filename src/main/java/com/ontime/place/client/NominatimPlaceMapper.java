package com.ontime.place.client;

import com.ontime.place.dto.PlaceResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Nominatim 항목을 API 응답 형식으로 바꾼다.
 *
 * <ul>
 *   <li>이름: {@code name}. 비어 있으면 {@code display_name} 의 첫 부분(쉼표 앞)
 *   <li>주소: 한국식 순서로 큰 지역부터 적는다. 시·도, 시, 군, 구 다음에 도로명(+ 건물 번호)이 있으면 도로명을, 없으면 동·읍·면 중
 *       하나를 붙인다. 우편번호와 나라는 넣지 않는다. 적을 것이 없으면 null
 *   <li>좌표가 없거나 숫자가 아니거나 범위를 벗어난 항목은 고를 수 없으므로 뺀다
 * </ul>
 */
final class NominatimPlaceMapper {

  private static final List<String> REGION_KEYS =
      List.of("province", "state", "city", "county", "borough");
  private static final List<String> LOCALITY_KEYS =
      List.of("suburb", "quarter", "town", "village", "city_district", "neighbourhood");

  private NominatimPlaceMapper() {}

  static List<PlaceResponse> toPlaces(NominatimPlace[] places) {
    if (places == null) {
      return List.of();
    }
    List<PlaceResponse> result = new ArrayList<>();
    for (NominatimPlace place : places) {
      toPlace(place).ifPresent(result::add);
    }
    return List.copyOf(result);
  }

  static Optional<PlaceResponse> toPlace(NominatimPlace place) {
    if (place == null) {
      return Optional.empty();
    }
    Optional<Double> latitude = coordinate(place.lat(), 90);
    Optional<Double> longitude = coordinate(place.lon(), 180);
    String name = name(place);
    if (latitude.isEmpty() || longitude.isEmpty() || name == null) {
      return Optional.empty();
    }
    return Optional.of(
        new PlaceResponse(name, address(place.address()), latitude.get(), longitude.get()));
  }

  private static String name(NominatimPlace place) {
    if (hasText(place.name())) {
      return place.name().strip();
    }
    if (hasText(place.displayName())) {
      String first = place.displayName().split(",", 2)[0].strip();
      return first.isEmpty() ? null : first;
    }
    return null;
  }

  static String address(Map<String, String> address) {
    if (address == null) {
      return null;
    }
    List<String> parts = new ArrayList<>();
    for (String key : REGION_KEYS) {
      addDistinct(parts, address.get(key));
    }
    String road = address.get("road");
    if (hasText(road)) {
      String houseNumber = address.get("house_number");
      addDistinct(parts, hasText(houseNumber) ? road.strip() + " " + houseNumber.strip() : road);
    } else {
      LOCALITY_KEYS.stream()
          .map(address::get)
          .filter(NominatimPlaceMapper::hasText)
          .findFirst()
          .ifPresent(locality -> addDistinct(parts, locality));
    }
    return parts.isEmpty() ? null : String.join(" ", parts);
  }

  private static void addDistinct(List<String> parts, String value) {
    if (hasText(value) && !parts.contains(value.strip())) {
      parts.add(value.strip());
    }
  }

  private static Optional<Double> coordinate(String value, double limit) {
    if (!hasText(value)) {
      return Optional.empty();
    }
    try {
      double parsed = Double.parseDouble(value.strip());
      return Double.isFinite(parsed) && Math.abs(parsed) <= limit
          ? Optional.of(parsed)
          : Optional.empty();
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }
}
