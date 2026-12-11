package com.ontime.global.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

/** 예외가 MVC 요청 처리 중에 던져졌을 때 GlobalExceptionHandler 가 실제로 잡아 응답을 만드는지 본다. */
@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

  @RestController
  static class ThrowingController {
    @GetMapping("/test/optimistic-lock")
    void optimisticLock() {
      throw new ObjectOptimisticLockingFailureException("MeetingGroup", 1L);
    }

    @GetMapping("/test/business-default")
    void businessDefault() {
      throw new BusinessException(ErrorCode.OWNER_ONLY);
    }

    @GetMapping("/test/business-custom")
    void businessCustom() {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "rule: 규칙에 맞게 입력해 주세요.");
    }
  }

  private final MockMvc mockMvc =
      MockMvcBuilders.standaloneSetup(new ThrowingController())
          .setControllerAdvice(new GlobalExceptionHandler())
          .build();

  @Test
  @DisplayName("요청 처리 중 낙관적 락 충돌이 나면 409 CONCURRENT_UPDATE 응답이 된다")
  void optimisticLockFailure_duringRequest_respondsConcurrentUpdate() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get("/test/optimistic-lock"));

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"))
        .andExpect(jsonPath("$.message").value("다른 요청과 동시에 바뀌었어요. 다시 시도해 주세요."));
  }

  @Test
  @DisplayName("ErrorCode 만으로 던진 BusinessException 은 ErrorCode 의 기본 메시지로 응답한다")
  void businessException_codeOnly_respondsDefaultMessage() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get("/test/business-default"));

    // then
    result
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("OWNER_ONLY"))
        .andExpect(jsonPath("$.message").value("방장만 할 수 있어요."));
  }

  @Test
  @DisplayName("안내 문구와 함께 던진 BusinessException 은 그 문구로 응답하고 상태와 코드는 ErrorCode 를 따른다")
  void businessException_withMessage_respondsGivenMessage() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get("/test/business-custom"));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.message").value("rule: 규칙에 맞게 입력해 주세요."));
  }

  @Test
  @DisplayName("클라이언트 연결이 끊겨 응답을 쓸 수 없는 예외는 같은 예외를 다시 던지고 서버 오류 로그를 남기지 않는다")
  void handleUnexpected_asyncRequestNotUsable_rethrowsSameException(CapturedOutput output) {
    // given
    AsyncRequestNotUsableException disconnected = new AsyncRequestNotUsableException("연결 끊김");

    // when & then
    assertThatThrownBy(() -> new GlobalExceptionHandler().handleUnexpected(disconnected))
        .isSameAs(disconnected);
    assertThat(output.getOut()).doesNotContain("처리하지 못한 예외");
  }

  @Test
  @DisplayName("AuthenticationException 은 같은 예외를 다시 던져 Spring Security 에 맡기고 서버 오류 로그를 남기지 않는다")
  void handleUnexpected_authenticationException_rethrowsSameException(CapturedOutput output) {
    // given
    BadCredentialsException authentication = new BadCredentialsException("인증 실패");

    // when & then
    assertThatThrownBy(() -> new GlobalExceptionHandler().handleUnexpected(authentication))
        .isSameAs(authentication);
    assertThat(output.getOut()).doesNotContain("처리하지 못한 예외");
  }
}
