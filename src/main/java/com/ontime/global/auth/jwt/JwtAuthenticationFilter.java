package com.ontime.global.auth.jwt;

import com.ontime.global.error.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * {@code Authorization: Bearer {액세스 토큰}} 을 검증하고, 성공하면 사용자 id({@code Long})를 principal 로 하는 인증을
 * {@link SecurityContext} 에 넣는다.
 *
 * <p>헤더가 없거나 토큰이 틀리면(접두어 아님, 빈 값, 위조, 만료) 인증하지 않고 그대로 넘긴다. 막힌 경로는 인가 단계에서 진입점이
 * {@code 401} 로 끝내고, 열린 경로(토큰 재발급 등)는 남아 있는 만료 토큰 때문에 막히지 않는다.
 *
 * <p>인증을 요청 속성에도 저장한다. 없는 경로의 404 처럼 {@code /error} 로 다시 디스패치될 때(이 필터는 다시 돌지 않음) 인증이
 * 이어져야 401/403 이 아니라 원래 상태 코드로 끝난다.
 *
 * <p>{@code @Component} 로 등록하지 않는다. 서블릿 필터로도 자동 등록되어 보안 필터 체인 밖에서 한 번 더 돌기 때문이다.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  static final String BEARER_PREFIX = "Bearer ";

  private final JwtProvider jwtProvider;
  private final SecurityContextRepository contextRepository =
      new RequestAttributeSecurityContextRepository();

  public JwtAuthenticationFilter(JwtProvider jwtProvider) {
    this.jwtProvider = jwtProvider;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String token = bearerToken(request.getHeader(HttpHeaders.AUTHORIZATION));
    if (token != null) {
      authenticate(token, request, response);
    }
    chain.doFilter(request, response);
  }

  private static String bearerToken(String header) {
    // 인증 방식 이름은 대소문자를 가리지 않는다. (RFC 9110)
    if (header == null
        || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      return null;
    }
    String token = header.substring(BEARER_PREFIX.length()).trim();
    return token.isEmpty() ? null : token;
  }

  private void authenticate(
      String token, HttpServletRequest request, HttpServletResponse response) {
    Long userId;
    try {
      userId = jwtProvider.verify(token);
    } catch (BusinessException e) {
      return;
    }
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
    SecurityContextHolder.setContext(context);
    contextRepository.saveContext(context, request, response);
  }
}
