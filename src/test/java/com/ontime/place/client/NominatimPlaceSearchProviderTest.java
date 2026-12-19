package com.ontime.place.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.place.config.PlaceSearchProperties;
import com.ontime.place.dto.PlaceResponse;
import com.ontime.support.FakeNominatimServer.Request;
import com.ontime.support.FakeNominatimServer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** 가짜 Nominatim 서버로 보낸 요청의 모양, 응답 변환, 외부 실패의 에러 코드를 본다. 호출 제한은 {@link NominatimRateLimiterTest}. */
class NominatimPlaceSearchProviderTest {

  private static final String USER_AGENT = "OnTime/test (+https://github.com/dkegldh/OnTime)";

  private static final String GANGNAM =
      """
      [{"place_id":1,"licence":"Data © OpenStreetMap contributors","lat":"37.5002304",
        "lon":"127.0268054","category":"railway","type":"station","name":"강남역",
        "display_name":"강남역, 강남대로, 역삼1동, 강남구, 서울특별시, 06614, 대한민국",
        "address":{"railway":"강남역","road":"강남대로","suburb":"역삼1동","borough":"강남구",
                   "city":"서울특별시","postcode":"06614","country":"대한민국","country_code":"kr"},
        "boundingbox":["37.50","37.51","127.02","127.03"]}]
      """;

  private final FakeNominatimServer server = new FakeNominatimServer();
  private final NominatimRateLimiter rateLimiter = mock(NominatimRateLimiter.class);

  @BeforeEach
  void setUp() {
    server.reset();
  }

  @AfterEach
  void tearDown() {
    server.close();
  }

  private NominatimPlaceSearchProvider provider(String contactEmail) {
    PlaceSearchProperties properties =
        new PlaceSearchProperties(
            Duration.ofHours(24),
            new PlaceSearchProperties.Nominatim(
                server.baseUrl(),
                USER_AGENT,
                contactEmail,
                Duration.ofSeconds(1),
                Duration.ofMillis(300),
                Duration.ofSeconds(1),
                Duration.ofSeconds(2)));
    return new NominatimPlaceSearchProvider(properties, rateLimiter);
  }

  @Test
  @DisplayName("정책대로 /search 에 q, jsonv2, 국내, 한국어, limit, 주소 상세, 앱 User-Agent 를 보내고 결과를 바꿔 돌려준다")
  void search_sendsPolicyParams_mapsResult() {
    // given
    server.respond(200, GANGNAM);

    // when
    List<PlaceResponse> result = provider("").search("강남역", 10);

    // then
    assertThat(result)
        .containsExactly(new PlaceResponse("강남역", "서울특별시 강남구 강남대로", 37.5002304, 127.0268054));
    assertThat(server.requests()).hasSize(1);
    Request request = server.requests().get(0);
    assertThat(request.path()).isEqualTo("/search");
    assertThat(request.params())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "q", "강남역",
                "format", "jsonv2",
                "countrycodes", "kr",
                "accept-language", "ko",
                "limit", "10",
                "addressdetails", "1"));
    assertThat(request.userAgent()).isEqualTo(USER_AGENT);
  }

  @Test
  @DisplayName("연락 메일이 설정돼 있으면 email 파라미터로 함께 보낸다")
  void search_contactEmail_sentAsEmailParam() {
    // when
    provider("ops@example.com").search("강남역", 10);

    // then
    assertThat(server.requests().get(0).params()).containsEntry("email", "ops@example.com");
  }

  @Test
  @DisplayName("연락 메일은 앞뒤 공백을 지우고, + 같은 문자는 인코딩해 그대로 보낸다")
  void search_contactEmailWithSpacesAndPlus_sentStrippedAndEncoded() {
    // when
    provider(" ops+osm@example.com ").search("강남역", 10);

    // then
    assertThat(server.requests().get(0).params()).containsEntry("email", "ops+osm@example.com");
  }

  @ParameterizedTest(name = "[{0}]")
  @NullAndEmptySource
  @ValueSource(strings = {"  ", "\t"})
  @DisplayName("연락 메일이 없거나 비어 있거나 공백뿐이면 email 파라미터를 보내지 않는다")
  void search_blankContactEmail_noEmailParam(String contactEmail) {
    // when
    provider(contactEmail).search("강남역", 10);

    // then
    assertThat(server.requests().get(0).params()).doesNotContainKey("email");
  }

  @Test
  @DisplayName("검색어의 &, +, =, # 은 다른 파라미터로 새지 않고 검색어 그대로 간다")
  void search_specialCharacters_encodedInsideQ() {
    // when
    provider("").search("A&B+C=D #1", 10);

    // then
    Map<String, String> params = server.requests().get(0).params();
    assertThat(params).containsEntry("q", "A&B+C=D #1");
    assertThat(params).hasSize(6);
  }

  @Test
  @DisplayName("결과가 없으면 빈 목록이다 (에러 아님)")
  void search_emptyArray_emptyList() {
    // given
    server.respond(200, "[]");

    // when, then
    assertThat(provider("").search("없는장소", 10)).isEmpty();
  }

  @Test
  @DisplayName("호출 제한에서 거절되면 외부 서버를 부르지 않고 그 에러를 그대로 올린다")
  void search_rateLimited_noRequest() {
    // given
    doThrow(new BusinessException(ErrorCode.PLACE_SEARCH_UNAVAILABLE))
        .when(rateLimiter)
        .acquire();

    // when, then
    assertThatThrownBy(() -> provider("").search("강남역", 10))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    assertThat(server.requests()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(ints = {500, 503, 429, 403})
  @DisplayName("외부 서버 5xx, 429(호출 초과), 403(차단)은 PLACE_SEARCH_UNAVAILABLE 이다")
  void search_errorStatus_unavailable(int status) {
    // given
    server.respond(status, "{\"error\":\"x\"}");

    // when, then
    assertUnavailable(provider(""));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(ints = {301, 302, 304})
  @DisplayName("리다이렉트를 따라가지 않으므로 3xx 는 본문이 없어도 PLACE_SEARCH_UNAVAILABLE 이다 (결과 없음으로 보지 않음)")
  void search_redirectStatus_unavailable(int status) {
    // given
    server.respond(status, "");

    // when, then
    assertUnavailable(provider(""));
  }

  @Test
  @DisplayName("204 처럼 본문이 없는 2xx 도 PLACE_SEARCH_UNAVAILABLE 이다")
  void search_noContent_unavailable() {
    // given
    server.respond(204, "");

    // when, then
    assertUnavailable(provider(""));
  }

  @Test
  @DisplayName("응답이 읽기 시간 제한보다 늦으면 PLACE_SEARCH_UNAVAILABLE 이다")
  void search_slowResponse_unavailable() {
    // given: 읽기 제한 300ms
    server.respondAfter(Duration.ofMillis(1500), GANGNAM);

    // when, then
    assertThatThrownBy(() -> provider("").search("강남역", 10))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
  }

  @ParameterizedTest(name = "[{0}]")
  @ValueSource(strings = {"", "null", "[{\"name\":", "{\"name\":\"강남역\"}"})
  @DisplayName("200 이라도 본문이 없거나 null 이거나 읽을 수 없으면(깨진 JSON, 배열이 아님) PLACE_SEARCH_UNAVAILABLE 이다")
  void search_unreadableOrMissingBody_unavailable(String body) {
    // given
    server.respond(200, body);

    // when, then
    assertUnavailable(provider(""));
  }

  @Test
  @DisplayName("서버에 연결할 수 없으면 PLACE_SEARCH_UNAVAILABLE 이다")
  void search_connectionRefused_unavailable() {
    // given
    NominatimPlaceSearchProvider provider = provider("");
    server.close();

    // when, then
    assertThatThrownBy(() -> provider.search("강남역", 10))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
  }

  @Test
  @DisplayName("출처 문구는 OpenStreetMap 표시 문구다")
  void attribution_osm() {
    // when, then
    assertThat(provider("").attribution()).isEqualTo("© OpenStreetMap contributors");
  }

  private static void assertUnavailable(NominatimPlaceSearchProvider provider) {
    assertThatThrownBy(() -> provider.search("강남역", 10))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
  }
}
