package com.ontime.global.config;

import com.ontime.global.auth.oauth.NonPersistingAuthorizedClientRepository;
import com.ontime.global.auth.oauth.OAuth2LoginFailureHandler;
import com.ontime.global.auth.oauth.OAuth2LoginSuccessHandler;
import com.ontime.global.auth.oauth.SocialOAuth2UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

  private final SocialOAuth2UserService socialOAuth2UserService;
  private final OAuth2LoginSuccessHandler oauth2LoginSuccessHandler;
  private final OAuth2LoginFailureHandler oauth2LoginFailureHandler;

  @Bean
  public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    http
        .csrf(csrf -> csrf.disable())
        // STATELESS 는 SecurityContext 를 세션에 저장하지 않는다는 뜻이다. 소셜 로그인의 인가 요청(state)은 Spring 기본
        // 저장소인 HTTP 세션에 잠깐 보관된다. (인스턴스를 여러 대 띄우면 공유 저장소가 필요: Phase 7)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(auth -> auth
            .requestMatchers(
                "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**", "/api/v1/health")
            .permitAll()
            // Phase 4(JWT) 전까지 API 인증은 @LoginUser(X-User-Id)가 담당한다.
            .requestMatchers("/api/**")
            .permitAll()
            .anyRequest().authenticated())
        // oauth2Login 을 켜면 기본 진입점이 Spring 기본 로그인 페이지(/login) 리다이렉트로 바뀐다. REST API 서버라 그 전과
        // 같은 403 을 유지한다. (없는 경로 등 /error 디스패치도 여기로 온다)
        .exceptionHandling(e -> e.authenticationEntryPoint(new Http403ForbiddenEntryPoint()))
        // 시작: /oauth2/authorization/{google|kakao}, 콜백: /login/oauth2/code/{registrationId}
        .oauth2Login(oauth2 -> oauth2
            .authorizedClientRepository(new NonPersistingAuthorizedClientRepository())
            .userInfoEndpoint(userInfo -> userInfo.userService(socialOAuth2UserService))
            .successHandler(oauth2LoginSuccessHandler)
            .failureHandler(oauth2LoginFailureHandler));
    return http.build();
  }
}
