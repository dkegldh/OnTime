package com.ontime.place.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.place.dto.PlaceResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class NominatimPlaceMapperTest {

  private static Map<String, String> address(String... keyValues) {
    Map<String, String> map = new LinkedHashMap<>();
    for (int i = 0; i < keyValues.length; i += 2) {
      map.put(keyValues[i], keyValues[i + 1]);
    }
    return map;
  }

  @Test
  @DisplayName("서울 도로명 주소는 시, 구, 도로명 순이고 동·우편번호·나라는 넣지 않는다")
  void address_seoulRoad_cityBoroughRoad() {
    // given
    Map<String, String> address =
        address(
            "highway", "강남역",
            "road", "강남대로",
            "suburb", "역삼1동",
            "borough", "강남구",
            "city", "서울특별시",
            "postcode", "06614",
            "country", "대한민국",
            "country_code", "kr");

    // when, then
    assertThat(NominatimPlaceMapper.address(address)).isEqualTo("서울특별시 강남구 강남대로");
  }

  @Test
  @DisplayName("도 아래 시·구 주소는 도, 시, 구, 도로명 + 건물 번호 순이다")
  void address_provinceCityBoroughRoadNumber() {
    // given
    Map<String, String> address =
        address(
            "building", "아이디스 타워",
            "house_number", "344",
            "road", "판교로",
            "quarter", "삼평동",
            "suburb", "판교",
            "borough", "분당구",
            "city", "성남시",
            "province", "경기도",
            "postcode", "13493");

    // when, then
    assertThat(NominatimPlaceMapper.address(address)).isEqualTo("경기도 성남시 분당구 판교로 344");
  }

  @Test
  @DisplayName("도로명이 없으면 지역 뒤에 동을 붙인다")
  void address_noRoad_appendsSuburb() {
    // given
    Map<String, String> address =
        address("suburb", "역삼1동", "borough", "강남구", "city", "서울특별시");

    // when, then
    assertThat(NominatimPlaceMapper.address(address)).isEqualTo("서울특별시 강남구 역삼1동");
  }

  @Test
  @DisplayName("군 지역은 도, 군, 읍 순이다")
  void address_county_provinceCountyTown() {
    // given
    Map<String, String> address =
        address("town", "양평읍", "county", "양평군", "province", "경기도");

    // when, then
    assertThat(NominatimPlaceMapper.address(address)).isEqualTo("경기도 양평군 양평읍");
  }

  @Test
  @DisplayName("같은 이름이 두 단계에 나오면 한 번만 적는다 (세종특별자치시)")
  void address_duplicateRegion_writtenOnce() {
    // given
    Map<String, String> address =
        address("road", "한누리대로", "city", "세종특별자치시", "state", "세종특별자치시");

    // when, then
    assertThat(NominatimPlaceMapper.address(address)).isEqualTo("세종특별자치시 한누리대로");
  }

  @Test
  @DisplayName("주소에 나라·우편번호만 있으면 null 이다")
  void address_countryAndPostcodeOnly_null() {
    // given
    Map<String, String> address = address("country", "대한민국", "postcode", "06614");

    // when, then
    assertThat(NominatimPlaceMapper.address(address)).isNull();
  }

  @Test
  @DisplayName("주소가 없으면 null 이다")
  void address_missing_null() {
    // when, then
    assertThat(NominatimPlaceMapper.address(null)).isNull();
  }

  @Test
  @DisplayName("이름이 있으면 이름을, 좌표는 문자열을 숫자로 바꿔 쓴다")
  void toPlace_withName_usesNameAndParsesCoordinates() {
    // given
    NominatimPlace place =
        new NominatimPlace(
            " 강남역 ",
            "강남역, 강남대로, 역삼1동, 강남구, 서울특별시, 06614, 대한민국",
            "37.5002304",
            "127.0268054",
            address("road", "강남대로", "borough", "강남구", "city", "서울특별시"));

    // when, then
    assertThat(NominatimPlaceMapper.toPlace(place))
        .contains(new PlaceResponse("강남역", "서울특별시 강남구 강남대로", 37.5002304, 127.0268054));
  }

  @Test
  @DisplayName("이름이 비어 있으면 전체 주소의 첫 부분을 이름으로 쓴다")
  void toPlace_blankName_usesFirstPartOfDisplayName() {
    // given
    NominatimPlace place =
        new NominatimPlace(
            " ", "판교로 344, 판교로, 분당구, 성남시, 경기도, 대한민국", "37.4", "127.1", null);

    // when, then
    assertThat(NominatimPlaceMapper.toPlace(place))
        .contains(new PlaceResponse("판교로 344", null, 37.4, 127.1));
  }

  @Test
  @DisplayName("좌표가 없거나 숫자가 아니거나 범위를 벗어난 항목, 이름을 정할 수 없는 항목은 뺀다")
  void toPlaces_invalidItems_skipped() {
    // given
    NominatimPlace ok = new NominatimPlace("정상", null, "37.5", "127.0", null);
    NominatimPlace[] places = {
      new NominatimPlace("위도 없음", null, null, "127.0", null),
      new NominatimPlace("위도 문자", null, "abc", "127.0", null),
      new NominatimPlace("위도 범위 밖", null, "90.0001", "127.0", null),
      new NominatimPlace("경도 범위 밖", null, "37.5", "-180.0001", null),
      new NominatimPlace("NaN", null, "NaN", "127.0", null),
      new NominatimPlace(null, " , 뒤", "37.5", "127.0", null),
      new NominatimPlace(null, null, "37.5", "127.0", null),
      null,
      ok
    };

    // when
    List<PlaceResponse> result = NominatimPlaceMapper.toPlaces(places);

    // then
    assertThat(result).containsExactly(new PlaceResponse("정상", null, 37.5, 127.0));
  }

  @ParameterizedTest(name = "위도 {0}, 경도 {1}")
  @CsvSource({"-90, 180, -90.0, 180.0", "90, -180, 90.0, -180.0"})
  @DisplayName("좌표 범위의 끝값(위도 ±90, 경도 ±180)은 받는다")
  void toPlace_coordinateBounds_accepted(
      String lat, String lon, double expectedLat, double expectedLon) {
    // given
    NominatimPlace place = new NominatimPlace("끝", null, lat, lon, null);

    // when, then
    assertThat(NominatimPlaceMapper.toPlace(place))
        .contains(new PlaceResponse("끝", null, expectedLat, expectedLon));
  }
}
