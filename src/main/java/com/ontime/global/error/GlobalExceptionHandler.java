package com.ontime.global.error;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {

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
}
