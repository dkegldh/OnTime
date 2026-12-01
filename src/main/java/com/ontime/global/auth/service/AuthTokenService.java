package com.ontime.global.auth.service;

import com.ontime.global.auth.dto.IssuedTokens;
import com.ontime.global.auth.jwt.JwtProperties;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.global.auth.token.OneTimeTokenStore;
import com.ontime.global.auth.token.TokenType;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 로그인 코드 교환, 토큰 재발급, 로그아웃.
 *
 * <p>DB 를 쓰지 않고 Redis 만 쓰므로 {@code @Transactional} 을 붙이지 않는다. (붙이면 요청마다 쓰지 않는 DB 커넥션을 잡는다)
 * 원자성은 Redis {@code GETDEL} 로 얻는다.
 */
@Service
@RequiredArgsConstructor
public class AuthTokenService {

  /** 로그인 코드 유효기간. 프론트가 콜백을 받자마자 교환하므로 짧게 둔다. */
  public static final Duration LOGIN_CODE_TTL = Duration.ofSeconds(60);

  private final OneTimeTokenStore tokenStore;
  private final JwtProvider jwtProvider;
  private final JwtProperties jwtProperties;

  /** 소셜 로그인 성공 직후 프론트에 넘길 1회용 로그인 코드를 만든다. */
  public String issueLoginCode(Long userId) {
    return tokenStore.issue(TokenType.LOGIN_CODE, userId, LOGIN_CODE_TTL);
  }

  /** 로그인 코드를 액세스·리프레시 토큰으로 바꾼다. 코드는 한 번만 쓸 수 있다. */
  public IssuedTokens exchange(String loginCode) {
    Long userId =
        tokenStore
            .consume(TokenType.LOGIN_CODE, loginCode)
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_LOGIN_CODE));
    return issueTokens(userId);
  }

  /**
   * 리프레시 토큰으로 새 액세스·리프레시 토큰을 발급한다. 쓴 리프레시 토큰은 바로 폐기한다(rotation). 같은 토큰으로 동시에
   * 재발급하면 {@code GETDEL} 로 하나만 성공한다.
   */
  public IssuedTokens reissue(String refreshToken) {
    Long userId =
        tokenStore
            .consume(TokenType.REFRESH_TOKEN, refreshToken)
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN));
    return issueTokens(userId);
  }

  /** 리프레시 토큰을 폐기한다. 없거나 이미 폐기됐어도 성공이다(멱등). 액세스 토큰은 만료까지 둔다. */
  public void logout(String refreshToken) {
    tokenStore.revoke(TokenType.REFRESH_TOKEN, refreshToken);
  }

  private IssuedTokens issueTokens(Long userId) {
    String refreshToken =
        tokenStore.issue(TokenType.REFRESH_TOKEN, userId, jwtProperties.refreshTokenValidity());
    return new IssuedTokens(jwtProvider.issue(userId), refreshToken);
  }
}
