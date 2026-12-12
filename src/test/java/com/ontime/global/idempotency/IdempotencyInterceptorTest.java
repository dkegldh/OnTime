package com.ontime.global.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.util.ContentCachingResponseWrapper;

/** Redis 장애와 요청 결과에 따른 처리. Redis·DB 없이 저장소를 mock 으로 둔다. */
class IdempotencyInterceptorTest {

  private static final String KEY = "6f1c2a9e-0b4d-4c55-9d1e-3a7b8c9d0e1f";
  private static final Long USER_ID = 7L;
  private static final String STORE_KEY =
      "idempotency:7:POST:/api/v1/meeting-groups:" + KEY;

  static class Handlers {
    @Idempotent
    public void idempotent() {}
  }

  private final IdempotencyStore store = mock(IdempotencyStore.class);
  private final IdempotencyInterceptor interceptor = new IdempotencyInterceptor(store);
  private HandlerMethod handler;

  @BeforeEach
  void setUp() throws Exception {
    handler = new HandlerMethod(new Handlers(), Handlers.class.getMethod("idempotent"));
    SecurityContextHolder.getContext()
        .setAuthentication(new UsernamePasswordAuthenticationToken(USER_ID, null, null));
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private CachedBodyRequest request() throws Exception {
    MockHttpServletRequest raw = new MockHttpServletRequest("POST", "/api/v1/meeting-groups");
    raw.addHeader(IdempotencyInterceptor.HEADER, KEY);
    raw.setContent("{\"name\":\"토요일 모임\"}".getBytes(StandardCharsets.UTF_8));
    return new CachedBodyRequest(raw);
  }

  /** 처리 중 표시를 건 요청을 만든다. */
  private CachedBodyRequest claimedRequest(IdempotencyStore.Claim claim) throws Exception {
    given(store.begin(eq(STORE_KEY), anyString()))
        .willReturn(new IdempotencyStore.Begin(claim, null));
    CachedBodyRequest request = request();
    assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler)).isTrue();
    return request;
  }

  @Test
  @DisplayName("Redis 를 쓸 수 없으면 실행하지 않고 503 IDEMPOTENCY_UNAVAILABLE 로 거절한다 (fail-closed)")
  void preHandle_redisUnavailable_rejectsWithUnavailable() throws Exception {
    // given
    given(store.begin(anyString(), anyString()))
        .willThrow(new RedisConnectionFailureException("연결 실패"));

    // when & then
    CachedBodyRequest request = request();
    MockHttpServletResponse response = new MockHttpServletResponse();
    assertThatThrownBy(() -> interceptor.preHandle(request, response, handler))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.IDEMPOTENCY_UNAVAILABLE);
  }

  @Test
  @DisplayName("성공(2xx)하면 상태·Content-Type·본문을 저장한다")
  void afterCompletion_success_completesWithResponse() throws Exception {
    // given
    IdempotencyStore.Claim claim = new IdempotencyStore.Claim(STORE_KEY, "marker");
    CachedBodyRequest request = claimedRequest(claim);
    ContentCachingResponseWrapper response =
        new ContentCachingResponseWrapper(new MockHttpServletResponse());
    response.setStatus(201);
    response.setContentType("application/json");
    response.getOutputStream().write("{\"id\":1}".getBytes(StandardCharsets.UTF_8));

    // when
    interceptor.afterCompletion(request, response, handler, null);

    // then
    verify(store).complete(claim, 201, "application/json", null, "{\"id\":1}");
    verify(store, never()).release(any());
  }

  @Test
  @DisplayName("실패 응답(4xx)이면 저장하지 않고 처리 중 표시를 지운다")
  void afterCompletion_clientError_releases() throws Exception {
    // given
    IdempotencyStore.Claim claim = new IdempotencyStore.Claim(STORE_KEY, "marker");
    CachedBodyRequest request = claimedRequest(claim);
    ContentCachingResponseWrapper response =
        new ContentCachingResponseWrapper(new MockHttpServletResponse());
    response.setStatus(400);

    // when
    interceptor.afterCompletion(request, response, handler, null);

    // then
    verify(store).release(claim);
    verify(store, never()).complete(any(), anyInt(), any(), any(), any());
  }

  @Test
  @DisplayName("상태가 200 이어도 처리되지 않은 예외로 끝났으면 저장하지 않고 처리 중 표시를 지운다")
  void afterCompletion_unhandledException_releases() throws Exception {
    // given
    IdempotencyStore.Claim claim = new IdempotencyStore.Claim(STORE_KEY, "marker");
    CachedBodyRequest request = claimedRequest(claim);
    ContentCachingResponseWrapper response =
        new ContentCachingResponseWrapper(new MockHttpServletResponse());

    // when
    interceptor.afterCompletion(request, response, handler, new IllegalStateException("실패"));

    // then
    verify(store).release(claim);
    verify(store, never()).complete(any(), anyInt(), any(), any(), any());
  }

  @Test
  @DisplayName("결과를 저장하다 Redis 가 실패해도 예외를 밖으로 던지지 않는다 (응답은 이미 정해짐)")
  void afterCompletion_redisFailure_doesNotThrow() throws Exception {
    // given
    IdempotencyStore.Claim claim = new IdempotencyStore.Claim(STORE_KEY, "marker");
    CachedBodyRequest request = claimedRequest(claim);
    ContentCachingResponseWrapper response =
        new ContentCachingResponseWrapper(new MockHttpServletResponse());
    response.setStatus(201);
    willThrow(new RedisConnectionFailureException("연결 실패"))
        .given(store)
        .complete(any(), anyInt(), any(), any(), any());

    // when & then
    assertThatCode(() -> interceptor.afterCompletion(request, response, handler, null))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("처리 중 표시를 걸지 않은 요청(헤더 없음 등)은 끝나도 저장소를 건드리지 않는다")
  void afterCompletion_withoutClaim_doesNothing() throws Exception {
    // given
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/meeting-groups");
    MockHttpServletResponse response = new MockHttpServletResponse();
    response.setStatus(201);

    // when
    interceptor.afterCompletion(request, response, handler, null);

    // then
    verify(store, never()).complete(any(), anyInt(), any(), any(), any());
    verify(store, never()).release(any());
  }
}
