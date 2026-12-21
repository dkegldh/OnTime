package com.ontime.global.config;

import com.ontime.global.auth.ApiAuthenticationEntryPoint;
import com.ontime.global.auth.jwt.JwtAuthenticationFilter;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.global.auth.oauth.NonPersistingAuthorizedClientRepository;
import com.ontime.global.auth.oauth.OAuth2LoginFailureHandler;
import com.ontime.global.auth.oauth.OAuth2LoginSuccessHandler;
import com.ontime.global.auth.oauth.SocialOAuth2UserService;
import com.ontime.global.idempotency.IdempotencyInterceptor;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

  private final SocialOAuth2UserService socialOAuth2UserService;
  private final OAuth2LoginSuccessHandler oauth2LoginSuccessHandler;
  private final OAuth2LoginFailureHandler oauth2LoginFailureHandler;
  private final JwtProvider jwtProvider;
  private final ObjectMapper objectMapper;

  @Bean
  public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    http
        // 리프레시 토큰 쿠키는 SameSite=Strict 라 다른 사이트에서 시작한 요청에 실리지 않는다. 그 밖의 API 는 쿠키가 아니라
        // Authorization 헤더(액세스 토큰)로 인증하므로 CSRF 토큰을 쓰지 않는다.
        .csrf(csrf -> csrf.disable())
        .cors(Customizer.withDefaults())
        // STATELESS 는 SecurityContext 를 세션에 저장하지 않는다는 뜻이다. 소셜 로그인의 인가 요청(state)은 Spring 기본
        // 저장소인 HTTP 세션에 잠깐 보관된다. (인스턴스를 여러 대 띄우면 공유 저장소가 필요: Phase 7)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(auth -> auth
            .requestMatchers(
                "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**", "/api/v1/health")
            .permitAll()
            // 토큰 발급·재발급·로그아웃은 액세스 토큰 없이 부른다. (/api/** 를 인증 필수로 바꿔도 열려 있어야 함)
            .requestMatchers("/api/v1/auth/**")
            .permitAll()
            // 회차 실시간 상태(SSE)는 브라우저 EventSource 가 헤더를 붙일 수 없어, 액세스 토큰 대신 1회용 연결 토큰(쿼리)으로
            // 컨트롤러가 인증한다. 토큰은 인증된 요청(POST .../event-tickets)으로만 발급된다.
            .requestMatchers(HttpMethod.GET, "/api/v1/meetings/*/events")
            .permitAll()
            // 그 밖의 API 는 액세스 토큰이 있어야 한다. @LoginUser 를 빠뜨린 API 도 열리지 않는다.
            .requestMatchers("/api/**")
            .authenticated()
            .anyRequest().authenticated())
        .addFilterBefore(
            new JwtAuthenticationFilter(jwtProvider), UsernamePasswordAuthenticationFilter.class)
        // oauth2Login 을 켜면 기본 진입점이 Spring 기본 로그인 페이지(/login) 리다이렉트로 바뀐다. REST API 서버라 /api/** 는
        // 401 JSON, 그 밖의 경로는 403 으로 끝낸다.
        .exceptionHandling(
            e -> e.authenticationEntryPoint(new ApiAuthenticationEntryPoint(objectMapper)))
        // 시작: /oauth2/authorization/{google|kakao}, 콜백: /login/oauth2/code/{registrationId}
        .oauth2Login(oauth2 -> oauth2
            .authorizedClientRepository(new NonPersistingAuthorizedClientRepository())
            .userInfoEndpoint(userInfo -> userInfo.userService(socialOAuth2UserService))
            .successHandler(oauth2LoginSuccessHandler)
            .failureHandler(oauth2LoginFailureHandler));
    return http.build();
  }

  /**
   * 프론트 주소에서 오는 요청만 허용한다. 리프레시 토큰 쿠키를 실으려면 프론트가 {@code credentials: 'include'} 로 요청하고 서버가
   * {@code allowCredentials} 를 켜야 한다(이때 허용 출처에 {@code *} 를 쓸 수 없음). 생성 API 의 {@code Location} 헤더를 프론트가
   * 읽을 수 있게 노출하고, 저장된 응답을 다시 준 것인지 알리는 {@code Idempotent-Replayed} 도
   * 노출한다.
   */
  @Bean
  public CorsConfigurationSource corsConfigurationSource(
      @Value("${app.frontend-url}") String frontendUrl) {
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOrigins(List.of(frontendUrl));
    config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    config.setAllowedHeaders(List.of("*"));
    config.setExposedHeaders(List.of(HttpHeaders.LOCATION, IdempotencyInterceptor.REPLAYED_HEADER));
    config.setAllowCredentials(true);
    config.setMaxAge(Duration.ofHours(1));
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/api/**", config);
    return source;
  }
}
