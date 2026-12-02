package com.ontime.user.service;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.user.domain.User;
import com.ontime.user.dto.ChangeNicknameRequest;
import com.ontime.user.dto.UserResponse;
import com.ontime.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {

  private final UserRepository userRepository;

  public UserResponse getMe(Long userId) {
    return UserResponse.from(getUser(userId));
  }

  @Transactional
  public UserResponse changeNickname(Long userId, ChangeNicknameRequest request) {
    User user = getUser(userId);
    user.changeNickname(request.nickname());
    return UserResponse.from(user);
  }

  /** {@code @LoginUser} 가 존재를 확인한 id다. 그 사이 사용자가 없어졌으면 다시 로그인해야 하므로 {@code UNAUTHORIZED}. */
  private User getUser(Long userId) {
    return userRepository
        .findById(userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
  }

  public boolean exists(Long userId) {
    return userRepository.existsById(userId);
  }

  /**
   * 연관관계를 걸 때 쓰는 사용자 참조(프록시)를 돌려준다. 조회 쿼리를 보내지 않는다.
   *
   * <p>존재 여부는 호출하는 쪽이 이미 확인했다고 가정한다. (예: {@code @LoginUser} 가 검증한 id)
   */
  public User getReference(Long userId) {
    return userRepository.getReferenceById(userId);
  }
}
