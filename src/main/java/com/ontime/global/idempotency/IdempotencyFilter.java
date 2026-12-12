package com.ontime.global.idempotency;

import com.ontime.global.error.ErrorCode;
import com.ontime.global.error.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code Idempotency-Key} 를 다룰 요청만 요청 본문을 다시 읽을 수 있게, 응답 본문을 저장할 수 있게 감싼다. 판정과 저장은 {@link
 * IdempotencyInterceptor} 가 한다.
 *
 * <ul>
 *   <li>감싸는 요청: 헤더가 있고, {@code /api/} 아래의 POST 이고, 액세스 토큰으로 인증된 요청. ({@link Idempotent} API 는 모두
 *       인증이 필요한 POST 다) 그 밖의 요청은 그대로 지나간다. 이 필터는 보안 필터 뒤에서 돈다.
 *   <li>본문은 {@link #MAX_BODY_BYTES} 까지만 읽는다. 넘으면 실행하지 않고 {@code 413
 *       IDEMPOTENCY_BODY_TOO_LARGE}. 헤더 하나로 서버가 큰 본문을 메모리에 올리지 않게 한다. 대상 API 의 본문은
 *       1KB 안쪽이다.
 * </ul>
 *
 * <p>인증 주체를 봐야 하므로 보안 필터({@code SecurityProperties.DEFAULT_FILTER_ORDER}, -100) 뒤에 있어야 한다. 그래서 순서를
 * {@link Ordered#LOWEST_PRECEDENCE} 로 적어 둔다. 앞으로 옮기면 주체를 보지 못해 감싸지 않고, 헤더를 붙인 요청이 모두 503 이
 * 된다. 필터는 핸들러를 모르므로 {@link Idempotent} 가 아닌 API 도 헤더를 붙이면 본문 상한이 걸린다. JSON 본문만 받는 지금은
 * 문제가 없지만, multipart/form 을 받는 POST 를 만들면 이 필터가 본문을 먼저 읽으므로 범위를 다시 정해야 한다.
 *
 * <p>응답 본문은 체인이 끝난 뒤 실제 응답으로 복사된다. 그래서 인터셉터는 클라이언트가 응답을 받기 전에 결과를 Redis 에 저장한다.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class IdempotencyFilter extends OncePerRequestFilter {

  static final int MAX_BODY_BYTES = 64 * 1024;

  private final ObjectMapper objectMapper;

  public IdempotencyFilter(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getHeader(IdempotencyInterceptor.HEADER) == null
        || !HttpMethod.POST.matches(request.getMethod())
        || !request.getRequestURI().startsWith("/api/")
        || !isTokenAuthenticated();
  }

  private static boolean isTokenAuthenticated() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getPrincipal() instanceof Long;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    CachedBodyRequest cachedRequest;
    try {
      cachedRequest = new CachedBodyRequest(request, MAX_BODY_BYTES);
    } catch (CachedBodyRequest.BodyTooLargeException e) {
      writeError(response, ErrorCode.IDEMPOTENCY_BODY_TOO_LARGE);
      return;
    }
    ContentCachingResponseWrapper cachingResponse = new ContentCachingResponseWrapper(response);
    try {
      chain.doFilter(cachedRequest, cachingResponse);
    } finally {
      cachingResponse.copyBodyToResponse();
    }
  }

  /** 컨트롤러 밖이라 {@code GlobalExceptionHandler} 를 거치지 않으므로 같은 형식을 직접 쓴다. */
  private void writeError(HttpServletResponse response, ErrorCode code) throws IOException {
    response.setStatus(code.getStatus().value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    objectMapper.writeValue(
        response.getOutputStream(), new ErrorResponse(code.name(), code.getMessage()));
  }
}
