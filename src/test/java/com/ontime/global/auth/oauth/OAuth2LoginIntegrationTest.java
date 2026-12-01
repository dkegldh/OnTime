package com.ontime.global.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Security 필터 체인에 소셜 로그인이 연결됐는지 본다. 제공자와의 실제 토큰 교환은 외부 호출이라 다루지 않고, 그 뒤 단계(사용자 정보
 * 해석, 가입, 핸들러)는 각 단위·통합 테스트에서 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OAuth2LoginIntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private UserRepository userRepository;

  private UriComponents authorizationRedirect(String registrationId) throws Exception {
    String location =
        mockMvc
            .perform(get("/oauth2/authorization/" + registrationId))
            .andExpect(status().is3xxRedirection())
            .andReturn()
            .getResponse()
            .getRedirectedUrl();
    return UriComponentsBuilder.fromUriString(location).build();
  }

  @Test
  @DisplayName("카카오 로그인 시작은 카카오 인가 페이지로 state 와 콜백 주소를 붙여 리다이렉트한다")
  void authorize_kakao_redirectsToKakaoWithStateAndCallback() throws Exception {
    // when
    UriComponents redirect = authorizationRedirect("kakao");

    // then
    assertThat(redirect.getScheme() + "://" + redirect.getHost() + redirect.getPath())
        .isEqualTo("https://kauth.kakao.com/oauth/authorize");
    assertThat(redirect.getQueryParams().getFirst("response_type")).isEqualTo("code");
    assertThat(redirect.getQueryParams().getFirst("state")).isNotBlank();
    assertThat(redirect.getQueryParams().getFirst("redirect_uri"))
        .isEqualTo("http://localhost/login/oauth2/code/kakao");
  }

  @Test
  @DisplayName("구글 로그인 시작은 scope 를 profile 하나만 요청한다 (openid, email 없음)")
  void authorize_google_requestsProfileScopeOnly() throws Exception {
    // when
    UriComponents redirect = authorizationRedirect("google");

    // then
    assertThat(redirect.getHost()).isEqualTo("accounts.google.com");
    assertThat(redirect.getQueryParams().getFirst("scope")).isEqualTo("profile");
    assertThat(redirect.getQueryParams().getFirst("redirect_uri"))
        .isEqualTo("http://localhost/login/oauth2/code/google");
  }

  @Test
  @DisplayName("로그인을 시작하지 않은 콜백(저장된 state 없음)은 프론트 콜백에 error=login_failed 로 보내고 사용자를 만들지 않는다")
  void callback_withoutAuthorizationRequest_redirectsToFailure() throws Exception {
    // given
    long usersBefore = userRepository.count();

    // when, then
    mockMvc
        .perform(
            get("/login/oauth2/code/kakao").param("code", "any-code").param("state", "forged"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("http://localhost:5173/oauth/callback?error=login_failed"));
    assertThat(userRepository.count()).isEqualTo(usersBefore);
  }

  @Test
  @DisplayName("제공자가 동의 거부(error=access_denied)로 돌려보내도 error=login_failed 로 리다이렉트한다")
  void callback_accessDenied_redirectsToFailure() throws Exception {
    // when, then
    mockMvc
        .perform(
            get("/login/oauth2/code/kakao").param("error", "access_denied").param("state", "s"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("http://localhost:5173/oauth/callback?error=login_failed"));
  }
}
