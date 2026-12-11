package com.ontime.global.error;

import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 컨트롤러까지 온 요청의 예외를 {@code {"code","message"}} 로 응답한다.
 *
 * <p>보안 필터에서 끝나는 인증 실패(401)는 여기를 거치지 않고 {@code ApiAuthenticationEntryPoint} 가 같은 형식으로 쓴다.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

  /**
   * 상태 코드를 가진 Spring MVC 표준 예외({@link org.springframework.web.ErrorResponse}) 중 {@code ErrorCode} 로 바꾸는
   * 것. 없는 경로({@code NoResourceFoundException}), 지원하지 않는 메서드·Content-Type, 필수 요청 파라미터 누락 등이다.
   */
  private static final Map<Integer, ErrorCode> FRAMEWORK_ERROR_CODES =
      Map.of(
          400, ErrorCode.VALIDATION_FAILED,
          404, ErrorCode.NOT_FOUND,
          405, ErrorCode.METHOD_NOT_ALLOWED,
          415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);

  /**
   * 메시지는 예외의 메시지를 쓴다. {@code new BusinessException(code)} 는 {@code code} 의 기본 메시지를, {@code new
   * BusinessException(code, message)} 는 더 구체적인 안내 문구(사용자에게 그대로 보여줄 한국어)를 가진다.
   */
  @ExceptionHandler(BusinessException.class)
  public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
    ErrorCode code = e.getErrorCode();
    return ResponseEntity.status(code.getStatus())
        .body(new ErrorResponse(code.name(), e.getMessage()));
  }

  /** 낙관적 락 충돌(@Version). 먼저 커밋된 변경을 지키고 나중 요청은 다시 시도하게 한다. */
  @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
  public ResponseEntity<ErrorResponse> handleOptimisticLock(
      ObjectOptimisticLockingFailureException e) {
    return handleBusiness(new BusinessException(ErrorCode.CONCURRENT_UPDATE));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException e) {
    String message = e.getBindingResult().getFieldErrors().stream()
        .findFirst()
        .map(err -> err.getField() + ": " + err.getDefaultMessage())
        .orElse(ErrorCode.VALIDATION_FAILED.getMessage());
    return ResponseEntity.badRequest()
        .body(new ErrorResponse(ErrorCode.VALIDATION_FAILED.name(), message));
  }

  /** 요청 파라미터 검증 실패(@RequestParam 의 @Min 등), 타입 불일치, 읽을 수 없는 JSON 본문(잘못된 enum 값 등). */
  @ExceptionHandler({
    HandlerMethodValidationException.class,
    MethodArgumentTypeMismatchException.class,
    HttpMessageNotReadableException.class
  })
  public ResponseEntity<ErrorResponse> handleBadRequest(Exception e) {
    ErrorCode code = ErrorCode.VALIDATION_FAILED;
    return ResponseEntity.badRequest().body(new ErrorResponse(code.name(), code.getMessage()));
  }

  /**
   * 위 핸들러가 잡지 않은 모든 예외. 더 구체적인 핸들러가 있으면 그쪽이 먼저 쓰인다.
   *
   * <ul>
   *   <li>Spring MVC 표준 예외(4xx): {@link #FRAMEWORK_ERROR_CODES} 에 있는 상태면 그 {@code ErrorCode} 로 응답하고,
   *       Spring 이 정한 헤더({@code Allow}, {@code Accept} 등)는 그대로 붙인다. 없는 상태(406 등)는 다시 던져 Spring 기본
   *       처리에 맡긴다. 406 은 클라이언트가 JSON 을 받지 않겠다는 뜻이라 이 형식으로 쓸 수 없다.
   *   <li>Spring MVC 표준 예외(5xx, 예: {@code MissingPathVariableException}): 서버 쪽 실수이므로 아래 서버 오류와 같이
   *       로그를 남기고 500 으로 응답한다.
   *   <li>보안 예외: 다시 던져 Spring Security 가 401/403 으로 처리하게 한다.
   *   <li>클라이언트 연결 끊김: 응답을 쓸 수 없으므로 다시 던져 Spring 기본 처리(로그만)에 맡긴다.
   *   <li>그 밖: 처리하지 못한 서버 오류. 스택 트레이스는 로그에만 남기고 응답에는 내부 메시지를 넣지 않는다.
   * </ul>
   *
   * <p>{@code @ExceptionHandler} 가 받은 예외를 그대로 다시 던지면 다음 예외 처리기(Spring 기본)가 원래 예외를 처리한다.
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorResponse> handleUnexpected(Exception e) throws Exception {
    if (e instanceof org.springframework.web.ErrorResponse framework
        && !framework.getStatusCode().is5xxServerError()) {
      ErrorCode code = FRAMEWORK_ERROR_CODES.get(framework.getStatusCode().value());
      if (code == null) {
        throw e;
      }
      return ResponseEntity.status(code.getStatus())
          .headers(framework.getHeaders())
          .body(new ErrorResponse(code.name(), code.getMessage()));
    }
    if (e instanceof AccessDeniedException
        || e instanceof AuthenticationException
        || e instanceof AsyncRequestNotUsableException) {
      throw e;
    }
    log.error("처리하지 못한 예외", e);
    ErrorCode code = ErrorCode.INTERNAL_SERVER_ERROR;
    return ResponseEntity.status(code.getStatus())
        .body(new ErrorResponse(code.name(), code.getMessage()));
  }
}
