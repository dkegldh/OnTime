package com.ontime.global.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 소셜 로그인 콜백으로 받은 1회용 로그인 코드. (발급하는 코드는 43자) */
public record LoginCodeRequest(@NotBlank @Size(max = 100) String code) {}
