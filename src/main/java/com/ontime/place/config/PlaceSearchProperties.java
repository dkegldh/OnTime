package com.ontime.place.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 장소 검색 설정 ({@code ontime.place-search.*}).
 *
 * @param cacheTtl 같은 검색어 결과를 Redis 에 보관하는 시간
 * @param nominatim Nominatim 제공자 설정
 */
@ConfigurationProperties("ontime.place-search")
public record PlaceSearchProperties(Duration cacheTtl, Nominatim nominatim) {

  /**
   * Nominatim 설정. 이용 정책: https://operations.osmfoundation.org/policies/nominatim/
   *
   * @param baseUrl 검색 서버 주소
   * @param userAgent 앱을 알아볼 수 있는 User-Agent (정책상 필수)
   * @param contactEmail 운영자가 연락할 메일. 환경 변수 {@code OSM_CONTACT_EMAIL}. 비어 있으면 보내지 않는다
   * @param connectTimeout 연결 시간 제한
   * @param readTimeout 응답 시간 제한
   * @param minInterval 서버 전체에서 요청 사이의 최소 간격 (정책: 초당 1회)
   * @param maxWait 앞 요청 때문에 기다릴 수 있는 최대 시간. 더 기다려야 하면 바로 거절한다
   */
  public record Nominatim(
      String baseUrl,
      String userAgent,
      String contactEmail,
      Duration connectTimeout,
      Duration readTimeout,
      Duration minInterval,
      Duration maxWait) {}
}
