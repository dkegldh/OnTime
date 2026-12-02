package com.ontime.global.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.user.service.UserService;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.ServletWebRequest;

@ExtendWith(MockitoExtension.class)
class LoginUserArgumentResolverTest {

  @Mock private UserService userService;

  private LoginUserArgumentResolver resolver;

  @BeforeEach
  void setUp() {
    resolver = new LoginUserArgumentResolver(userService);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @SuppressWarnings("unused")
  private static class Handler {
    void withLoginUser(@LoginUser Long userId) {}

    void withoutAnnotation(Long userId) {}

    void withLoginUserString(@LoginUser String userId) {}
  }

  private static MethodParameter parameterOf(String methodName, Class<?> type) throws Exception {
    Method method = Handler.class.getDeclaredMethod(methodName, type);
    return new MethodParameter(method, 0);
  }

  private static void authenticateAs(Authentication authentication) {
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private static Authentication tokenAuthentication(Long userId) {
    return UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of());
  }

  private Long resolve() throws Exception {
    return resolver.resolveArgument(
        parameterOf("withLoginUser", Long.class),
        null,
        new ServletWebRequest(new MockHttpServletRequest()),
        null);
  }

  private void assertUnauthorized() {
    assertThatThrownBy(this::resolve)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.UNAUTHORIZED);
  }

  @Test
  @DisplayName("@LoginUser가 붙은 Long 파라미터를 지원한다")
  void supportsParameter_loginUserLong_returnsTrue() throws Exception {
    // when
    boolean supported = resolver.supportsParameter(parameterOf("withLoginUser", Long.class));

    // then
    assertThat(supported).isTrue();
  }

  @Test
  @DisplayName("@LoginUser가 없는 Long 파라미터는 지원하지 않는다")
  void supportsParameter_withoutAnnotation_returnsFalse() throws Exception {
    // when
    boolean supported = resolver.supportsParameter(parameterOf("withoutAnnotation", Long.class));

    // then
    assertThat(supported).isFalse();
  }

  @Test
  @DisplayName("@LoginUser가 붙어도 Long이 아니면 지원하지 않는다")
  void supportsParameter_nonLongType_returnsFalse() throws Exception {
    // when
    boolean supported =
        resolver.supportsParameter(parameterOf("withLoginUserString", String.class));

    // then
    assertThat(supported).isFalse();
  }

  @Test
  @DisplayName("토큰으로 인증된 사용자가 존재하면 그 id를 돌려준다")
  void resolveArgument_authenticatedExistingUser_returnsUserId() throws Exception {
    // given
    authenticateAs(tokenAuthentication(7L));
    given(userService.exists(7L)).willReturn(true);

    // when
    Long userId = resolve();

    // then
    assertThat(userId).isEqualTo(7L);
  }

  @Test
  @DisplayName("인증이 없으면 UNAUTHORIZED로 거절한다")
  void resolveArgument_noAuthentication_throwsUnauthorized() {
    // given: SecurityContext 에 인증이 없음

    // when & then
    assertUnauthorized();
  }

  @Test
  @DisplayName("익명 인증(principal이 사용자 id가 아님)이면 UNAUTHORIZED로 거절한다")
  void resolveArgument_anonymous_throwsUnauthorized() {
    // given
    authenticateAs(
        new AnonymousAuthenticationToken(
            "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

    // when & then
    assertUnauthorized();
  }

  @Test
  @DisplayName("토큰은 맞지만 사용자가 없으면 UNAUTHORIZED로 거절한다")
  void resolveArgument_authenticatedButUserMissing_throwsUnauthorized() {
    // given
    authenticateAs(tokenAuthentication(99L));
    given(userService.exists(99L)).willReturn(false);

    // when & then
    assertUnauthorized();
  }
}
