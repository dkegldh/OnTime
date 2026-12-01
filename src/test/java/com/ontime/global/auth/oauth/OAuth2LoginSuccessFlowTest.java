package com.ontime.global.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 시작 → 콜백 → 성공/실패 핸들러를 Security 필터 체인으로 한 번에 지나는 테스트. 외부 호출인 토큰 교환과 userinfo 조회만 바꾸고,
 * 인가 요청(state) 저장·검증, 성공 핸들러 연결, 제공자 토큰 저장 여부는 실제 설정을 탄다. 사용자 정보 해석과 가입은
 * SocialOAuth2UserServiceTest, SocialLoginServiceTest 에서 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OAuth2LoginSuccessFlowTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private OAuth2AuthorizedClientService authorizedClientService;

  @MockitoBean
  private OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenResponseClient;

  @MockitoSpyBean private SocialOAuth2UserService socialOAuth2UserService;

  @BeforeEach
  void setUp() {
    given(tokenResponseClient.getTokenResponse(any()))
        .willReturn(
            OAuth2AccessTokenResponse.withToken("provider-access-token")
                .tokenType(OAuth2AccessToken.TokenType.BEARER)
                .expiresIn(60)
                .build());
  }

  /** 로그인을 시작해 세션에 인가 요청을 저장하고, 제공자가 돌려줄 state 를 꺼낸다. */
  private String startLogin(MockHttpSession session) throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/oauth2/authorization/kakao").session(session))
            .andExpect(status().is3xxRedirection())
            .andReturn();
    // state 는 Base64 라 '=' 가 %3D 로 인코딩되어 있다. 제공자가 돌려줄 때처럼 디코딩한 값을 쓴다.
    String encoded =
        UriComponentsBuilder.fromUriString(result.getResponse().getRedirectedUrl())
            .build()
            .getQueryParams()
            .getFirst("state");
    return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("시작한 로그인의 state 로 콜백이 오면 성공 핸들러가 프론트 콜백으로 newUser 를 붙여 리다이렉트한다")
  void callback_validState_redirectsToSuccessWithNewUser() throws Exception {
    // given
    doReturn(new SocialLoginUser(1L, true)).when(socialOAuth2UserService).loadUser(any());
    MockHttpSession session = new MockHttpSession();
    String state = startLogin(session);

    // when, then
    mockMvc
        .perform(
            get("/login/oauth2/code/kakao")
                .session(session)
                .param("code", "provider-code")
                .param("state", state))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("http://localhost:5173/oauth/callback?newUser=true"));
  }

  @Test
  @DisplayName("로그인에 성공해도 제공자 토큰을 서버에 저장하지 않는다")
  void callback_success_doesNotStoreProviderToken() throws Exception {
    // given
    doReturn(new SocialLoginUser(1L, false)).when(socialOAuth2UserService).loadUser(any());
    MockHttpSession session = new MockHttpSession();
    String state = startLogin(session);

    // when: 로그인 자체는 성공해야 저장 여부를 볼 의미가 있다
    mockMvc
        .perform(
            get("/login/oauth2/code/kakao")
                .session(session)
                .param("code", "provider-code")
                .param("state", state))
        .andExpect(redirectedUrl("http://localhost:5173/oauth/callback?newUser=false"));

    // then: 기본 저장소였다면 (kakao, principal 이름 "1") 로 저장된다
    assertThat(authorizedClientService.<OAuth2AuthorizedClient>loadAuthorizedClient("kakao", "1"))
        .isNull();
  }
}
