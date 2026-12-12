package com.ontime.global.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * {@code Idempotency-Key} 헤더가 있는 요청만 요청 본문을 다시 읽을 수 있게, 응답 본문을 저장할 수 있게 감싼다. 판정과 저장은 {@link
 * IdempotencyInterceptor} 가 한다. 헤더가 없는 요청은 그대로 지나간다.
 *
 * <p>응답 본문은 체인이 끝난 뒤 실제 응답으로 복사된다. 그래서 인터셉터는 클라이언트가 응답을 받기 전에 결과를 Redis 에 저장한다.
 */
@Component
public class IdempotencyFilter extends OncePerRequestFilter {

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getHeader(IdempotencyInterceptor.HEADER) == null;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    ContentCachingResponseWrapper cachingResponse = new ContentCachingResponseWrapper(response);
    try {
      chain.doFilter(new CachedBodyRequest(request), cachingResponse);
    } finally {
      cachingResponse.copyBodyToResponse();
    }
  }
}
