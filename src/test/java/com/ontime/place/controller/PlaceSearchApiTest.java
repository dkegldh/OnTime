package com.ontime.place.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.place.client.Sleeper;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.FakeNominatimServer;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * {@code GET /api/v1/places} 를 가짜 Nominatim 서버로 끝까지 본다: 응답 형식, 요청 검증, 캐시, 호출 제한, 외부 실패. 호출 제한의
 * 기다림은 실제로 자지 않고 {@link MutableClock} 을 그만큼 옮긴다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({
  TestcontainersConfiguration.class,
  MutableClockConfig.class,
  PlaceSearchApiTest.ClockSleeperConfig.class
})
class PlaceSearchApiTest {

  private static final String PATH = "/api/v1/places";
  private static final FakeNominatimServer SERVER = new FakeNominatimServer();
  private static final List<Duration> SLEEPS = new CopyOnWriteArrayList<>();

  private static final String TWELVE_PLACES = twelvePlaces();

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockSleeperConfig {

    @Bean
    @Primary
    Sleeper clockSleeper(MutableClock mutableClock) {
      return duration -> {
        SLEEPS.add(duration);
        mutableClock.setInstant(mutableClock.instant().plus(duration));
      };
    }
  }

  @DynamicPropertySource
  static void nominatim(DynamicPropertyRegistry registry) {
    registry.add("ontime.place-search.nominatim.base-url", SERVER::baseUrl);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private MutableClock clock;
  @Autowired private StringRedisTemplate redis;
  @Autowired private UserRepository userRepository;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private JdbcTemplate jdbcTemplate;

  private String token;

  @BeforeEach
  void setUp() {
    redis.getConnectionFactory().getConnection().serverCommands().flushAll();
    clock.setInstant(MutableClockConfig.NOW);
    SERVER.reset();
    SLEEPS.clear();
    User user = userRepository.save(User.create("검색자"));
    token = "Bearer " + jwtProvider.issue(user.getId()).token();
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  @AfterAll
  static void stopServer() {
    SERVER.close();
  }

  private static String twelvePlaces() {
    StringBuilder json = new StringBuilder("[");
    for (int i = 1; i <= 12; i++) {
      if (i > 1) {
        json.append(',');
      }
      json.append(
          """
          {"name":"장소%d","display_name":"장소%d, 강남대로, 강남구, 서울특별시, 대한민국",
           "lat":"37.%d","lon":"127.%d",
           "address":{"road":"강남대로","borough":"강남구","city":"서울특별시","country":"대한민국"}}
          """
              .formatted(i, i, i, i));
    }
    return json.append(']').toString();
  }

  private ResultActions search(String query) throws Exception {
    return mockMvc.perform(get(PATH).param("query", query).header(HttpHeaders.AUTHORIZATION, token));
  }

  private ResultActions search(String query, String size) throws Exception {
    return mockMvc.perform(
        get(PATH)
            .param("query", query)
            .param("size", size)
            .header(HttpHeaders.AUTHORIZATION, token));
  }

  @Test
  @DisplayName("검색 결과를 이름, 짧은 주소, 좌표로 주고 OpenStreetMap 출처 문구를 붙인다")
  void search_returnsItemsAndAttribution() throws Exception {
    // given
    SERVER.respond(
        200,
        """
        [{"name":"아이디스 타워","display_name":"아이디스 타워, 344, 판교로, 분당구, 성남시, 경기도, 13493, 대한민국",
          "lat":"37.4013","lon":"127.1086",
          "address":{"building":"아이디스 타워","house_number":"344","road":"판교로","borough":"분당구",
                     "city":"성남시","province":"경기도","postcode":"13493","country":"대한민국"}},
         {"name":"","display_name":"판교역, 분당구, 성남시, 경기도, 대한민국","lat":"37.3948","lon":"127.1112"}]
        """);

    // when, then
    search("판교로 344")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(jsonPath("$.items[0].name").value("아이디스 타워"))
        .andExpect(jsonPath("$.items[0].address").value("경기도 성남시 분당구 판교로 344"))
        .andExpect(jsonPath("$.items[0].latitude").value(37.4013))
        .andExpect(jsonPath("$.items[0].longitude").value(127.1086))
        .andExpect(jsonPath("$.items[1].name").value("판교역"))
        .andExpect(jsonPath("$.items[1].address").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.items[1]", org.hamcrest.Matchers.hasKey("address")))
        .andExpect(jsonPath("$.attribution").value("© OpenStreetMap contributors"));
    assertThat(SERVER.requests()).hasSize(1);
    assertThat(SERVER.requests().get(0).params())
        .containsEntry("q", "판교로 344")
        .containsEntry("limit", "10")
        .doesNotContainKey("email");
  }

  @Test
  @DisplayName("결과가 없으면 200 과 빈 items 다")
  void search_noResult_emptyItems() throws Exception {
    // given
    SERVER.respond(200, "[]");

    // when, then
    search("없는장소")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(0))
        .andExpect(jsonPath("$.attribution").value("© OpenStreetMap contributors"));
  }

  @Test
  @DisplayName("size 를 안 주면 10개, size=2 면 앞에서 2개다. 외부에는 항상 10개를 요청한다")
  void search_size_defaultTenAndTruncates() throws Exception {
    // given
    SERVER.respond(200, TWELVE_PLACES);

    // when, then
    search("강남")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(10))
        .andExpect(jsonPath("$.items[9].name").value("장소10"));
    search("역삼", "2")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(jsonPath("$.items[0].name").value("장소1"))
        .andExpect(jsonPath("$.items[1].name").value("장소2"));
    assertThat(SERVER.requests())
        .extracting(request -> request.params().get("limit"))
        .containsExactly("10", "10");
  }

  @Test
  @DisplayName("같은 검색어(앞뒤·연속 공백만 다름)는 캐시에서 주고 외부를 다시 부르지 않는다. 다른 size 도 같은 캐시를 쓴다")
  void search_sameQuery_servedFromCache() throws Exception {
    // given
    SERVER.respond(200, TWELVE_PLACES);
    search("스타벅스 강남점").andExpect(status().isOk());
    SERVER.respond(500, "{}");

    // when, then: 외부가 500 이어도 캐시에서 온다
    search("  스타벅스   강남점 ", "3")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(3))
        .andExpect(jsonPath("$.items[0].name").value("장소1"));
    assertThat(SERVER.requests()).hasSize(1);
    assertThat(SERVER.requests().get(0).params()).containsEntry("q", "스타벅스 강남점");
  }

  @Test
  @DisplayName("캐시는 24시간 보관하고, 결과가 없는 검색어도 캐시한다")
  void search_cacheTtl24h_emptyResultCached() throws Exception {
    // given
    SERVER.respond(200, "[]");

    // when
    search("없는장소").andExpect(status().isOk());
    search("없는장소").andExpect(status().isOk());

    // then
    assertThat(SERVER.requests()).hasSize(1);
    Long ttl = redis.getExpire("place-search:result:없는장소", TimeUnit.SECONDS);
    assertThat(ttl).isBetween(Duration.ofHours(24).toSeconds() - 5, Duration.ofHours(24).toSeconds());
  }

  @Test
  @DisplayName("다른 검색어는 외부를 다시 부르고, 앞 요청과 같은 순간이면 1초 기다린 뒤 부른다")
  void search_differentQueries_secondWaitsOneSecond() throws Exception {
    // when
    search("강남역").andExpect(status().isOk());
    search("홍대입구역").andExpect(status().isOk());

    // then
    assertThat(SERVER.requests())
        .extracting(request -> request.params().get("q"))
        .containsExactly("강남역", "홍대입구역");
    assertThat(SLEEPS).containsExactly(Duration.ofSeconds(1));
  }

  @Test
  @DisplayName("요청이 몰려 2초 넘게 기다려야 하면 외부를 부르지 않고 503 PLACE_SEARCH_UNAVAILABLE 이다")
  void search_queueFull_503WithoutCall() throws Exception {
    // given: 다른 요청들이 지금 + 2.001초까지 순서를 잡았다
    redis
        .opsForValue()
        .set(
            "place-search:nominatim:next-slot",
            String.valueOf(MutableClockConfig.NOW.plusMillis(2001).toEpochMilli()));

    // when, then
    search("강남역")
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("PLACE_SEARCH_UNAVAILABLE"))
        .andExpect(jsonPath("$.message").value("지금은 장소를 검색할 수 없어요. 잠시 후 다시 시도해 주세요."));
    assertThat(SERVER.requests()).isEmpty();
    assertThat(SLEEPS).isEmpty();
  }

  @Test
  @DisplayName("외부 검색이 실패하면 503 PLACE_SEARCH_UNAVAILABLE 이고, 실패는 캐시하지 않아 다음 요청은 다시 부른다")
  void search_upstreamError_503AndNotCached() throws Exception {
    // given
    SERVER.respond(500, "{}");

    // when, then
    search("강남역")
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("PLACE_SEARCH_UNAVAILABLE"));
    assertThat(redis.hasKey("place-search:result:강남역")).isFalse();

    SERVER.respond(200, TWELVE_PLACES);
    search("강남역").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(10));
    assertThat(SERVER.requests()).hasSize(2);
  }

  @Test
  @DisplayName("검색어가 없거나, 공백뿐이거나, 공백을 지운 뒤 100자를 넘으면 400 이고 외부를 부르지 않는다")
  void search_invalidQuery_400WithoutCall() throws Exception {
    mockMvc
        .perform(get(PATH).header(HttpHeaders.AUTHORIZATION, token))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    for (String query : new String[] {"", "   ", "\t\n", "가".repeat(101), " " + "😀".repeat(101)}) {
      search(query)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
          .andExpect(jsonPath("$.message").value("검색어를 1~100자로 입력해 주세요."));
    }
    assertThat(SERVER.requests()).isEmpty();
  }

  @Test
  @DisplayName("검색어는 공백을 지운 뒤 1자, 100자(이모지 100개 포함)까지 받는다")
  void search_queryLengthBounds_accepted() throws Exception {
    search(" 가 ").andExpect(status().isOk());
    search("  " + "가".repeat(100) + "  ").andExpect(status().isOk());
    search("😀".repeat(100)).andExpect(status().isOk());
    assertThat(SERVER.requests())
        .extracting(request -> request.params().get("q"))
        .containsExactly("가", "가".repeat(100), "😀".repeat(100));
  }

  @Test
  @DisplayName("size 는 1~10 이다. 0, 11, 숫자가 아니면 400 VALIDATION_FAILED 이고 외부를 부르지 않는다")
  void search_sizeBounds() throws Exception {
    for (String size : new String[] {"0", "11", "abc"}) {
      search("강남역", size)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(SERVER.requests()).isEmpty();

    // given
    SERVER.respond(200, TWELVE_PLACES);

    // when, then
    search("강남역", "1").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
    search("강남역", "10").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(10));
  }

  @Test
  @DisplayName("토큰이 없으면 401 이고 외부를 부르지 않는다")
  void search_noToken_401() throws Exception {
    mockMvc
        .perform(get(PATH).param("query", "강남역"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    assertThat(SERVER.requests()).isEmpty();
  }
}
