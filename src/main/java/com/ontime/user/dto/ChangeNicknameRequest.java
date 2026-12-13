package com.ontime.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 닉네임 변경 요청.
 *
 * <p>Bean Validation 을 쓰지 않는다. 거절 판정(없음, 빈 값, 공백뿐, 저장할 수 없는 문자, 길이)과 사유별 문구는 모두 {@code
 * User.changeNickname} 한 곳에서 한다. {@code @NotBlank} 로 검사하면 응답 문구 앞에 필드 이름({@code nickname: })이 붙어
 * 화면에 그대로 보이고, {@code @Size} 는 UTF-16 길이로 세서 이모지 1개를 2자로 본다. 명세의 필수 표시는 {@code @Schema} 로
 * 둔다.
 */
public record ChangeNicknameRequest(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String nickname) {}
