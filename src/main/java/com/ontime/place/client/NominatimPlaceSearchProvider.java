package com.ontime.place.client;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.place.config.PlaceSearchProperties;
import com.ontime.place.dto.PlaceResponse;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

/**
 * OpenStreetMap 검색(Nominatim) 제공자.
 *
 * <p>이용 정책(https://operations.osmfoundation.org/policies/nominatim/)을 지킨다.
 *
 * <ul>
 *   <li>앱을 알아볼 수 있는 User-Agent 와, 설정돼 있으면 연락 메일({@code email})을 보낸다.
 *   <li>요청은 서버 전체에서 초당 1회({@link NominatimRateLimiter}). 같은 검색어는 서비스가 캐시해 다시 부르지 않는다.
 *   <li>글자를 칠 때마다 부르는 자동완성에는 쓰지 않는다(프론트는 검색 버튼·엔터에서만 부름).
 *   <li>결과를 저장할 수 있는 대신 출처({@link #ATTRIBUTION})를 표시한다(ODbL).
 * </ul>
 *
 * <p>연결·응답 시간 초과, 2xx 가 아닌 응답(3xx, 429, 503 등), 읽을 수 없거나 없는 본문(빈 본문, {@code null})은 모두 {@code PLACE_SEARCH_UNAVAILABLE} 이다. 로그에는
 * 사용자가 입력한 검색어를 남기지 않는다.
 */
@Slf4j
@Component
public class NominatimPlaceSearchProvider implements PlaceSearchProvider {

  static final String ATTRIBUTION = "© OpenStreetMap contributors";

  private final RestClient restClient;
  private final NominatimRateLimiter rateLimiter;
  private final String contactEmail;

  public NominatimPlaceSearchProvider(
      PlaceSearchProperties properties, NominatimRateLimiter rateLimiter) {
    PlaceSearchProperties.Nominatim nominatim = properties.nominatim();
    HttpClient httpClient =
        HttpClient.newBuilder()
            .connectTimeout(nominatim.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(nominatim.readTimeout());
    this.restClient =
        RestClient.builder()
            .baseUrl(nominatim.baseUrl())
            .requestFactory(requestFactory)
            .defaultHeader(HttpHeaders.USER_AGENT, nominatim.userAgent())
            .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
            .build();
    this.rateLimiter = rateLimiter;
    this.contactEmail = nominatim.contactEmail();
  }

  @Override
  public List<PlaceResponse> search(String query, int limit) {
    rateLimiter.acquire();
    try {
      NominatimPlace[] places =
          restClient
              .get()
              .uri(uriBuilder -> searchUri(uriBuilder, query, limit))
              .retrieve()
              .onStatus(status -> !status.is2xxSuccessful(), NominatimPlaceSearchProvider::fail)
              .body(NominatimPlace[].class);
      if (places == null) {
        throw new RestClientException("응답 본문이 없음");
      }
      return NominatimPlaceMapper.toPlaces(places);
    } catch (RestClientException e) {
      log.warn("Nominatim 검색 실패: {}", e.toString());
      throw new BusinessException(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    }
  }

  /** RestClient 기본 처리는 4xx·5xx 만 실패로 본다. 리다이렉트를 따라가지 않으므로 3xx 등 2xx 가 아닌 응답은 모두 실패다. */
  private static void fail(HttpRequest request, ClientHttpResponse response) throws IOException {
    throw new RestClientException("2xx 가 아닌 응답: " + response.getStatusCode().value());
  }

  @Override
  public String attribution() {
    return ATTRIBUTION;
  }

  private java.net.URI searchUri(UriBuilder uriBuilder, String query, int limit) {
    Map<String, Object> values = new HashMap<>();
    values.put("q", query);
    uriBuilder
        .path("/search")
        .queryParam("q", "{q}")
        .queryParam("format", "jsonv2")
        .queryParam("countrycodes", "kr")
        .queryParam("accept-language", "ko")
        .queryParam("limit", limit)
        .queryParam("addressdetails", 1);
    if (contactEmail != null && !contactEmail.isBlank()) {
      values.put("email", contactEmail.strip());
      uriBuilder.queryParam("email", "{email}");
    }
    return uriBuilder.build(values);
  }
}
