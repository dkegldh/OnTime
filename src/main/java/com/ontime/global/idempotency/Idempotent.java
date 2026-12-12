package com.ontime.global.idempotency;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * {@code Idempotency-Key} 헤더로 중복 실행을 막을 API. 헤더가 없으면 아무것도 하지 않는다(선택 헤더).
 *
 * <p>같은 사용자가 같은 메서드·경로에 같은 키로 다시 보내면 다시 실행하지 않고 처음 성공한 응답을 돌려준다. 자세한 규칙은 {@link
 * IdempotencyInterceptor}.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Idempotent {}
