package com.ontime.global.idempotency;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;
import tools.jackson.core.JacksonException;

/**
 * {@link Idempotent} API 에 {@code Idempotency-Key} 헤더가 오면 같은 요청을 두 번 실행하지 않는다.
 *
 * <ul>
 *   <li>키 형식: 1~64자 {@code [A-Za-z0-9_-]}. 어기면 {@code 400 IDEMPOTENCY_KEY_INVALID}.
 *   <li>범위: 사용자 id + HTTP 메서드 + 요청 경로 + 키. 다른 사용자나 다른 API 의 같은 키와 섞이지 않는다.
 *   <li>처음 온 요청이 처리 중 표시를 걸고 실행한다. 성공(2xx)하면 상태·본문을 저장하고, 실패하면 표시를 지워 같은 키로 다시 시도할 수
 *       있게 한다(실패한 요청은 트랜잭션이 롤백돼 바뀐 것이 없다).
 *   <li>같은 키가 다시 오면: 요청(메서드·경로·쿼리·본문)이 다르면 {@code 422
 *       IDEMPOTENCY_KEY_REUSED}, 처리 중이면 {@code 409 IDEMPOTENCY_REQUEST_IN_PROGRESS}, 완료됐으면 저장된
 *       응답을 {@code Idempotent-Replayed: true} 와 함께 돌려준다.
 *   <li>Redis 를 쓸 수 없거나 저장된 값을 읽을 수 없으면 실행하지 않고 {@code 503 IDEMPOTENCY_UNAVAILABLE}
 *       (fail-closed). 중복 실행을 막겠다고 한 요청을 확인 없이 실행하지 않는다.
 * </ul>
 *
 * <p>요청·응답 본문은 {@link IdempotencyFilter} 가 감싸 둔다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotencyInterceptor implements HandlerInterceptor {

  public static final String HEADER = "Idempotency-Key";
  public static final String REPLAYED_HEADER = "Idempotent-Replayed";

  private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,64}");
  private static final String CLAIM_ATTRIBUTE = IdempotencyInterceptor.class.getName() + ".claim";

  private final IdempotencyStore store;

  @Override
  public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
      throws Exception {
    String idempotencyKey = request.getHeader(HEADER);
    if (idempotencyKey == null
        || !(handler instanceof HandlerMethod method)
        || !method.hasMethodAnnotation(Idempotent.class)) {
      return true;
    }
    if (!KEY_FORMAT.matcher(idempotencyKey).matches()) {
      throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_INVALID);
    }
    Long userId = currentUserId();
    if (userId == null) {
      // 인증이 없으면 @LoginUser 가 401 로 끝낸다.
      return true;
    }
    CachedBodyRequest cached = WebUtils.getNativeRequest(request, CachedBodyRequest.class);
    if (cached == null) {
      // 필터가 감싸지 않았다(설정 실수). 중복 확인 없이 실행하지 않는다.
      log.error(
          "Idempotency-Key 요청 본문이 감싸져 있지 않습니다: {} {}",
          request.getMethod(),
          request.getRequestURI());
      throw new BusinessException(ErrorCode.IDEMPOTENCY_UNAVAILABLE);
    }

    String key =
        IdempotencyStore.keyOf(
            userId, request.getMethod(), request.getRequestURI(), idempotencyKey);
    String requestHash = requestHash(request, cached.getBody());
    IdempotencyStore.Begin begin;
    try {
      begin = store.begin(key, requestHash);
    } catch (DataAccessException | JacksonException e) {
      // Redis 장애, 또는 저장된 값을 읽을 수 없음(깨진 값, 레코드 구조 변경)
      log.warn("Idempotency-Key 저장소를 쓸 수 없어 요청을 거절합니다", e);
      throw new BusinessException(ErrorCode.IDEMPOTENCY_UNAVAILABLE);
    }
    if (begin.claim() != null) {
      request.setAttribute(CLAIM_ATTRIBUTE, begin.claim());
      return true;
    }

    IdempotencyRecord existing = begin.existing();
    if (!existing.requestHash().equals(requestHash)) {
      throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
    }
    if (!existing.isCompleted()) {
      throw new BusinessException(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS);
    }
    replay(existing, response);
    return false;
  }

  @Override
  public void afterCompletion(
      HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
    if (!(request.getAttribute(CLAIM_ATTRIBUTE) instanceof IdempotencyStore.Claim claim)) {
      return;
    }
    ContentCachingResponseWrapper cachingResponse =
        WebUtils.getNativeResponse(response, ContentCachingResponseWrapper.class);
    int status = response.getStatus();
    try {
      if (ex == null && status >= 200 && status < 300 && cachingResponse != null) {
        store.complete(
            claim,
            status,
            response.getContentType(),
            response.getHeader(HttpHeaders.LOCATION),
            new String(cachingResponse.getContentAsByteArray(), StandardCharsets.UTF_8));
      } else {
        store.release(claim);
      }
    } catch (DataAccessException e) {
      // 응답은 이미 정해졌다. 처리 중 표시는 TTL 이 지나면 사라진다(README "알려진 한계").
      log.warn("Idempotency-Key 결과를 저장하지 못했습니다: {}", claim.key(), e);
    }
  }

  private static Long currentUserId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getPrincipal() instanceof Long userId
        ? userId
        : null;
  }

  private static String requestHash(HttpServletRequest request, byte[] body) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(request.getMethod().getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0);
      digest.update(request.getRequestURI().getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0);
      String query = request.getQueryString();
      digest.update((query == null ? "" : query).getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0);
      digest.update(body);
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.", e);
    }
  }

  private static void replay(IdempotencyRecord record, HttpServletResponse response)
      throws IOException {
    response.setStatus(record.status());
    if (record.contentType() != null) {
      response.setContentType(record.contentType());
    }
    if (record.location() != null) {
      response.setHeader(HttpHeaders.LOCATION, record.location());
    }
    response.setHeader(REPLAYED_HEADER, "true");
    if (record.body() != null) {
      byte[] body = record.body().getBytes(StandardCharsets.UTF_8);
      response.getOutputStream().write(body);
    }
  }
}
