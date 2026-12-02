package com.ontime.global.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 현재 요청한 사용자의 id({@code Long})를 컨트롤러 파라미터로 주입한다.
 *
 * <p>액세스 토큰은 보안 필터({@code JwtAuthenticationFilter})가 검증하고, 여기서는 그 결과에서 사용자 id를 꺼낸다.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface LoginUser {}
