package com.ontime.user.dto;

import com.ontime.user.domain.User;
import org.jspecify.annotations.Nullable;

/** 내 정보. 프로필 이미지가 없으면 {@code profileImageUrl} 은 null. */
public record UserResponse(Long id, String nickname, @Nullable String profileImageUrl) {

  public static UserResponse from(User user) {
    return new UserResponse(user.getId(), user.getNickname(), user.getProfileImageUrl());
  }
}
