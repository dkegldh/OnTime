package com.ontime.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 닉네임 변경 요청. 빈 값과 공백뿐인 값은 여기서 거절한다.
 *
 * <p>최대 길이는 {@code @Size} 로 검사하지 않는다. {@code @Size} 는 UTF-16 길이로 세서 이모지 1개를 2자로 본다. 앞뒤 공백 제거와
 * 코드 포인트 기준 길이 검사는 {@code User.changeNickname} 이 한다.
 */
public record ChangeNicknameRequest(@NotBlank String nickname) {}
