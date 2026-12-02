package com.ontime.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import java.net.http.HttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 인증 진입점 회귀 테스트. oauth2Login 을 켜면 기본 진입점이 Spring 기본 로그인 페이지({@code /login}) 리다이렉트로 바뀌어,
 * 없는 API 경로처럼 {@code /error} 로 넘어가는 요청이 HTML 로그인 페이지로 보내진다.
 *
 * <p>{@code /error} 디스패치는 MockMvc 가 재현하지 않으므로 실제 서버를 띄우고, 리다이렉트를 따라가지 않는 클라이언트로 본다. 토큰으로
 * 인증한 요청이 없는 경로로 가면 {@code /error} 로 다시 디스패치되는데, 그때도 인증이 이어져 404 로 끝나는지 여기서 본다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class SecurityEntryPointTest {

  @LocalServerPort private int port;
  @Autowired private JwtProvider jwtProvider;

  private RestClient client;

  @BeforeEach
  void setUp() {
    HttpClient noRedirect = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    client =
        RestClient.builder()
            .requestFactory(new JdkClientHttpRequestFactory(noRedirect))
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
  }

  private ResponseEntity<String> get(String path) {
    return client.get().uri(path).retrieve().toEntity(String.class);
  }

  @Test
  @DisplayName("토큰 없이 없는 API 경로를 부르면 로그인 페이지로 리다이렉트하지 않고 401 JSON 으로 끝난다")
  void unknownApiPath_noToken_unauthorizedWithoutRedirect() {
    // when
    ResponseEntity<String> response = get("/api/v1/no-such-path");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(401);
    assertThat(response.getHeaders().getLocation()).isNull();
    MediaType contentType = response.getHeaders().getContentType();
    assertThat(contentType).isNotNull();
    assertThat(contentType.isCompatibleWith(MediaType.APPLICATION_JSON))
        .as("Content-Type %s 는 application/json 이어야 한다", contentType)
        .isTrue();
    assertThat(response.getBody())
        .contains("\"code\":\"UNAUTHORIZED\"")
        .contains("\"message\":\"로그인이 필요해요.\"");
  }

  @Test
  @DisplayName("토큰으로 없는 API 경로를 부르면 /error 재디스패치에서도 인증이 이어져 404 로 끝난다")
  void unknownApiPath_withToken_notFound() {
    // given
    String token = jwtProvider.issue(1L).token();

    // when
    ResponseEntity<String> response =
        client
            .get()
            .uri("/api/v1/no-such-path")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .retrieve()
            .toEntity(String.class);

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(404);
  }

  @Test
  @DisplayName("Spring 기본 로그인 페이지(/login)를 내보내지 않는다")
  void defaultLoginPage_notServed() {
    // when
    ResponseEntity<String> response = get("/login");

    // then
    assertThat(response.getStatusCode().value()).isEqualTo(403);
    assertThat(response.getBody()).isNull();
  }
}
