package com.ontime.user.controller;

import com.ontime.global.auth.LoginUser;
import com.ontime.user.dto.ChangeNicknameRequest;
import com.ontime.user.dto.UserResponse;
import com.ontime.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "User", description = "내 정보")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/users/me")
public class UserController {

  private final UserService userService;

  @Operation(summary = "내 정보 조회")
  @GetMapping
  public UserResponse getMe(@LoginUser Long userId) {
    return userService.getMe(userId);
  }

  @Operation(
      summary = "닉네임 변경",
      description =
          "앞뒤의 공백과 보이지 않는 문자(NBSP, BOM, 폭 없는 공백 등)를 지운 뒤 1~20자(이모지 1개 = 1자)."
              + " 넘으면 자르지 않고 400 VALIDATION_FAILED.")
  @PatchMapping
  public UserResponse changeNickname(
      @LoginUser Long userId, @Valid @RequestBody ChangeNicknameRequest request) {
    return userService.changeNickname(userId, request);
  }
}
