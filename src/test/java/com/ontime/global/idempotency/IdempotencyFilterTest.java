package com.ontime.global.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.util.List;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

/** 본문을 감쌀 요청의 범위와 본문 상한. */
class IdempotencyFilterTest {

  private static final String KEY = "6f1c2a9e-0b4d-4c55-9d1e-3a7b8c9d0e1f";

  private final IdempotencyFilter filter = new IdempotencyFilter(JsonMapper.builder().build());

  @BeforeEach
  void setUp() {
    SecurityContextHolder.getContext()
        .setAuthentication(new UsernamePasswordAuthenticationToken(7L, null, null));
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private MockHttpServletRequest request(String method, String uri, int bodyBytes) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
    request.addHeader(IdempotencyInterceptor.HEADER, KEY);
    request.setContent("a".repeat(bodyBytes).getBytes(StandardCharsets.UTF_8));
    return request;
  }

  private MockFilterChain run(MockHttpServletRequest request, MockHttpServletResponse response)
      throws Exception {
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    return chain;
  }

  @Test
  @DisplayName("인증된 /api/ POST 요청에 헤더가 있으면 본문을 감싸 다음으로 넘긴다")
  void doFilter_apiPostAuthenticated_wrapped() throws Exception {
    // when
    MockFilterChain chain =
        run(request("POST", "/api/v1/meeting-groups", 10), new MockHttpServletResponse());

    // then
    assertThat(chain.getRequest()).isInstanceOf(CachedBodyRequest.class);
  }

  @Test
  @DisplayName("헤더가 없으면 감싸지 않는다")
  void doFilter_noHeader_notWrapped() throws Exception {
    // given
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/meeting-groups");

    // when
    MockFilterChain chain = run(request, new MockHttpServletResponse());

    // then
    assertThat(chain.getRequest()).isSameAs(request);
  }

  @Test
  @DisplayName("POST 가 아니면 감싸지 않는다")
  void doFilter_notPost_notWrapped() throws Exception {
    // given
    MockHttpServletRequest request = request("PATCH", "/api/v1/meeting-groups/1", 10);

    // when
    MockFilterChain chain = run(request, new MockHttpServletResponse());

    // then
    assertThat(chain.getRequest()).isSameAs(request);
  }

  @Test
  @DisplayName("/api/ 아래가 아니면 감싸지 않는다")
  void doFilter_notApiPath_notWrapped() throws Exception {
    // given
    MockHttpServletRequest request = request("POST", "/login", 10);

    // when
    MockFilterChain chain = run(request, new MockHttpServletResponse());

    // then
    assertThat(chain.getRequest()).isSameAs(request);
  }

  @Test
  @DisplayName("액세스 토큰으로 인증되지 않았으면 큰 본문이어도 읽지 않고 그대로 넘긴다")
  void doFilter_unauthenticated_notWrappedEvenIfLarge() throws Exception {
    // given
    SecurityContextHolder.clearContext();
    MockHttpServletRequest request =
        request("POST", "/api/v1/auth/token", IdempotencyFilter.MAX_BODY_BYTES + 1);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    MockFilterChain chain = run(request, response);

    // then
    assertThat(chain.getRequest()).isSameAs(request);
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("본문이 64KB 면 감싼다")
  void doFilter_bodyAtLimit_wrapped() throws Exception {
    // when
    MockFilterChain chain =
        run(
            request("POST", "/api/v1/meeting-groups", IdempotencyFilter.MAX_BODY_BYTES),
            new MockHttpServletResponse());

    // then
    assertThat(IdempotencyFilter.MAX_BODY_BYTES).isEqualTo(65_536);
    assertThat(chain.getRequest()).isInstanceOf(CachedBodyRequest.class);
  }

  @Test
  @DisplayName("본문이 64KB 를 넘으면 실행하지 않고 413 IDEMPOTENCY_BODY_TOO_LARGE 형식으로 응답한다")
  void doFilter_bodyOverLimit_tooLargeWithoutCallingChain() throws Exception {
    // given
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    MockFilterChain chain =
        run(
            request("POST", "/api/v1/meeting-groups", IdempotencyFilter.MAX_BODY_BYTES + 1),
            response);

    // then
    assertThat(chain.getRequest()).isNull();
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(response.getContentAsString(StandardCharsets.UTF_8))
        .contains("\"code\":\"IDEMPOTENCY_BODY_TOO_LARGE\"");
  }

  @Test
  @DisplayName("Content-Length 를 모르는(chunked) 큰 본문도 64KB 를 넘으면 413 이다")
  void doFilter_chunkedBodyOverLimit_rejected() throws Exception {
    // given: MockHttpServletRequest 의 Content-Length 는 본문 길이라, 모르는 길이(-1)로 바꾼다
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/api/v1/meeting-groups") {
          @Override
          public long getContentLengthLong() {
            return -1;
          }
        };
    request.addHeader(IdempotencyInterceptor.HEADER, KEY);
    request.setContent(
        "a".repeat(IdempotencyFilter.MAX_BODY_BYTES + 1).getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    MockFilterChain chain = run(request, response);

    // then
    assertThat(chain.getRequest()).isNull();
    assertThat(response.getStatus()).isEqualTo(413);
  }

  @Test
  @DisplayName("익명 인증(permitAll 경로의 anonymousUser)은 액세스 토큰 인증이 아니라 큰 본문이어도 읽지 않는다")
  void doFilter_anonymousAuthentication_notWrapped() throws Exception {
    // given: 실제 요청에서 permitAll 경로는 isAuthenticated() 가 true 인 익명 토큰을 갖는다
    SecurityContextHolder.getContext()
        .setAuthentication(
            new AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
    MockHttpServletRequest request =
        request("POST", "/api/v1/auth/token", IdempotencyFilter.MAX_BODY_BYTES + 1);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    MockFilterChain chain = run(request, response);

    // then
    assertThat(chain.getRequest()).isSameAs(request);
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("선언된 Content-Length 가 64KB 를 넘으면 본문을 읽지 않고 413 이다")
  void doFilter_declaredLengthOverLimit_rejectedWithoutReadingBody() throws Exception {
    // given: 읽으면 실패하는 본문
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/api/v1/meeting-groups") {
          @Override
          public long getContentLengthLong() {
            return IdempotencyFilter.MAX_BODY_BYTES + 1L;
          }

          @Override
          public ServletInputStream getInputStream() {
            return new ServletInputStream() {
              @Override
              public int read() {
                throw new AssertionError("선언된 길이가 크면 본문을 읽지 않아야 한다");
              }

              @Override
              public boolean isFinished() {
                return false;
              }

              @Override
              public boolean isReady() {
                return true;
              }

              @Override
              public void setReadListener(ReadListener listener) {}
            };
          }
        };
    request.addHeader(IdempotencyInterceptor.HEADER, KEY);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // when
    MockFilterChain chain = run(request, response);

    // then
    assertThat(chain.getRequest()).isNull();
    assertThat(response.getStatus()).isEqualTo(413);
  }
}
