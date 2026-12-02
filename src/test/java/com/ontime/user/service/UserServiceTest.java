package com.ontime.user.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.user.dto.ChangeNicknameRequest;
import com.ontime.user.repository.UserRepository;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@code @LoginUser} 가 존재를 확인한 뒤 사용자가 없어진 경우. HTTP 로는 재현하기 어려워(존재 확인이 먼저 막음) 단위 테스트로 본다.
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

  private static final Long MISSING_USER_ID = 99L;

  @Mock private UserRepository userRepository;

  private UserService userService;

  @BeforeEach
  void setUp() {
    userService = new UserService(userRepository);
    given(userRepository.findById(MISSING_USER_ID)).willReturn(Optional.empty());
  }

  @Test
  @DisplayName("내 정보 조회에서 사용자가 없으면 UNAUTHORIZED로 거절한다")
  void getMe_missingUser_throwsUnauthorized() {
    // given: @BeforeEach 에서 MISSING_USER_ID 조회가 빈 결과

    // when & then
    assertThatThrownBy(() -> userService.getMe(MISSING_USER_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.UNAUTHORIZED);
  }

  @Test
  @DisplayName("닉네임 변경에서 사용자가 없으면 UNAUTHORIZED로 거절한다")
  void changeNickname_missingUser_throwsUnauthorized() {
    // given: @BeforeEach 에서 MISSING_USER_ID 조회가 빈 결과
    ChangeNicknameRequest request = new ChangeNicknameRequest("지각대장");

    // when & then
    assertThatThrownBy(() -> userService.changeNickname(MISSING_USER_ID, request))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.UNAUTHORIZED);
  }
}
