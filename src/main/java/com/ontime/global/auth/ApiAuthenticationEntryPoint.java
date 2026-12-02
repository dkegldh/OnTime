package com.ontime.global.auth;

import com.ontime.global.error.ErrorCode;
import com.ontime.global.error.ErrorResponse;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import tools.jackson.databind.ObjectMapper;

/**
 * 인증되지 않은 요청을 끝낸다.
 *
 * <ul>
 *   <li>{@code /api/**}: {@code 401} + {@code {"code":"UNAUTHORIZED","message":...}}. 보안 필터에서 끝나는 요청은
 *       {@code GlobalExceptionHandler} 를 거치지 않으므로 같은 형식을 여기서 직접 쓴다.
 *   <li>그 밖의 경로: {@code 403}. Spring 기본 로그인 페이지({@code /login})로 리다이렉트하지 않는다.
 * </ul>
 */
public class ApiAuthenticationEntryPoint implements AuthenticationEntryPoint {

  private static final RequestMatcher API = PathPatternRequestMatcher.withDefaults().matcher("/api/**");

  private final ObjectMapper objectMapper;
  private final AuthenticationEntryPoint fallback = new Http403ForbiddenEntryPoint();

  public ApiAuthenticationEntryPoint(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  @Override
  public void commence(
      HttpServletRequest request,
      HttpServletResponse response,
      AuthenticationException authException)
      throws IOException, ServletException {
    if (!API.matches(request)) {
      fallback.commence(request, response, authException);
      return;
    }
    ErrorCode code = ErrorCode.UNAUTHORIZED;
    response.setStatus(code.getStatus().value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    objectMapper.writeValue(
        response.getOutputStream(), new ErrorResponse(code.name(), code.getMessage()));
  }
}
