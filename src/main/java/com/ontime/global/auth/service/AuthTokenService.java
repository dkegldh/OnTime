package com.ontime.global.auth.service;

import com.ontime.global.auth.dto.IssuedTokens;
import com.ontime.global.auth.jwt.JwtProperties;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.global.auth.token.OneTimeTokenStore;
import com.ontime.global.auth.token.RefreshTokenStore;
import com.ontime.global.auth.token.RefreshTokenStore.TokenUse;
import com.ontime.global.auth.token.TokenType;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 로그인 코드 교환, 토큰 재발급, 로그아웃.
 *
 * <p>DB 를 쓰지 않고 Redis 만 쓰므로 {@code @Transactional} 을 붙이지 않는다. (붙이면 요청마다 쓰지 않는 DB 커넥션을 잡는다)
 * 원자성은 Redis {@code GETDEL} 과 스크립트로 얻는다.
 */
@Service
@RequiredArgsConstructor
public class AuthTokenService {

  /** 로그인 코드 유효기간. 프론트가 콜백을 받자마자 교환하므로 짧게 둔다. */
  public static final Duration LOGIN_CODE_TTL = Duration.ofSeconds(60);

  /**
   * 재발급에 쓴 리프레시 토큰을 다시 받아 주는 시간. 여러 탭의 동시 재발급과, 응답을 받지 못해(새로고침, 연결 끊김) 옛 쿠키로 다시 오는
   * 요청을 받기 위해서다. 이 시간 동안은 탈취한 옛 토큰으로도 재발급할 수 있어 짧게 둔다. 처음 바꾼 시각부터 세고, 정각부터 거절한다.
   */
  public static final Duration REFRESH_REUSE_GRACE = Duration.ofSeconds(20);

  private final OneTimeTokenStore tokenStore;
  private final RefreshTokenStore refreshTokenStore;
  private final JwtProvider jwtProvider;
  private final JwtProperties jwtProperties;
  private final Clock clock;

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
    String refreshToken =
        refreshTokenStore.issueForNewSession(userId, jwtProperties.refreshTokenValidity());
    return new IssuedTokens(jwtProvider.issue(userId), refreshToken);
  }

  /**
   * 리프레시 토큰으로 새 액세스·리프레시 토큰을 발급한다. 쓴 리프레시 토큰은 바꾼다(rotation). 다만 처음 바꾼 뒤 {@link
   * #REFRESH_REUSE_GRACE} 동안은 같은 토큰이 다시 와도 같은 세션의 새 토큰을 준다(동시 재발급, 응답 유실). 그 세션을 로그아웃했으면
   * 유예 중이어도 거절한다.
   */
  public IssuedTokens reissue(String refreshToken) {
    Instant now = Instant.now(clock);
    TokenUse use =
        refreshTokenStore
            .use(refreshToken, now, REFRESH_REUSE_GRACE)
            .filter(found -> withinReuseGrace(found, now))
            .filter(found -> refreshTokenStore.isSessionActive(found.sessionId()))
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN));
    String newRefreshToken =
        refreshTokenStore.issue(
            use.userId(), use.sessionId(), jwtProperties.refreshTokenValidity());
    return new IssuedTokens(jwtProvider.issue(use.userId()), newRefreshToken);
  }

  /** 로그인 세션을 끝낸다. 그 세션의 리프레시 토큰은 유예 중인 옛 토큰까지 모두 쓸 수 없다. 없거나 이미 끝났어도 성공이다(멱등). 액세스 토큰은 만료까지 둔다. */
  public void logout(String refreshToken) {
    refreshTokenStore.revokeSession(refreshToken);
  }

  /** 지금 토큰이었으면 통과, 이미 바꾼 토큰이면 처음 바꾼 시각 + 유예 정각 전까지만 통과. */
  private static boolean withinReuseGrace(TokenUse use, Instant now) {
    return use.rotatedAt() == null || now.isBefore(use.rotatedAt().plus(REFRESH_REUSE_GRACE));
  }
}
