package com.ontime.user.dto;

/**
 * 소셜 로그인 결과.
 *
 * @param newUser 이번 로그인으로 사용자를 새로 만들었으면 true. 프론트가 닉네임 설정 화면을 띄울지 정하는 데 쓴다.
 */
public record SocialLoginResult(Long userId, boolean newUser) {}
