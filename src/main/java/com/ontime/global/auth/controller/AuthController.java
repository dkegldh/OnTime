package com.ontime.global.auth.controller;

import com.ontime.global.auth.dto.AccessTokenResponse;
import com.ontime.global.auth.dto.IssuedTokens;
import com.ontime.global.auth.dto.LoginCodeRequest;
import com.ontime.global.auth.service.AuthTokenService;
import com.ontime.global.auth.token.RefreshTokenCookies;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 토큰 발급(로그인 코드 교환), 재발급, 로그아웃. 리프레시 토큰은 HttpOnly 쿠키로만 주고받는다. */
@Tag(name = "Auth", description = "토큰 발급, 재발급, 로그아웃")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/auth")
public class AuthController {

  private final AuthTokenService authTokenService;
  private final RefreshTokenCookies refreshTokenCookies;

  @Operation(summary = "로그인 코드로 토큰 발급", description = "소셜 로그인 콜백의 code 를 한 번만 교환할 수 있다.")
  @PostMapping("/token")
  public ResponseEntity<AccessTokenResponse> token(@Valid @RequestBody LoginCodeRequest request) {
    return withRefreshCookie(authTokenService.exchange(request.code()));
  }

  /**
   * 실패(401)해도 쿠키를 지우지 않는다. 여러 탭이 재발급할 때 늦게 도착한 실패 응답이, 다른 탭이 방금 받은 새 쿠키까지 지우기 때문이다. 쓸 수
   * 없는 쿠키가 남아도 다음 재발급이 401 을 받을 뿐이다.
   */
  @Operation(
      summary = "토큰 재발급",
      description = "리프레시 토큰 쿠키로 새 액세스 토큰과 새 리프레시 토큰 쿠키를 받는다. 방금 쓴 쿠키도 20초 동안은 받아 준다.")
  @PostMapping("/reissue")
  public ResponseEntity<AccessTokenResponse> reissue(
      @CookieValue(name = RefreshTokenCookies.NAME, required = false) String refreshToken) {
    return withRefreshCookie(authTokenService.reissue(refreshToken));
  }

  @Operation(summary = "로그아웃", description = "로그인 세션을 끝내고(그 세션의 모든 리프레시 토큰 무효) 쿠키를 지운다. 이미 로그아웃했어도 204.")
  @PostMapping("/logout")
  public ResponseEntity<Void> logout(
      @CookieValue(name = RefreshTokenCookies.NAME, required = false) String refreshToken) {
    authTokenService.logout(refreshToken);
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, refreshTokenCookies.expired().toString())
        .build();
  }

  private ResponseEntity<AccessTokenResponse> withRefreshCookie(IssuedTokens tokens) {
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, refreshTokenCookies.of(tokens.refreshToken()).toString())
        .body(AccessTokenResponse.from(tokens));
  }
}
