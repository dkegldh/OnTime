package com.ontime.global.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.dto.IssuedTokens;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 로그인 코드 교환, 재발급(rotation), 로그아웃을 실제 Redis 로 본다. 동시 요청은 스레드마다 별도 Redis 명령이어야 경합이 재현되므로
 * 트랜잭션 없이 돌리고, 테스트마다 Redis 를 비운다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class AuthTokenServiceTest {

  private static final int THREADS = 10;
  private static final String LOGIN_CODES = "auth:login-code:*";
  private static final String REFRESH_TOKENS = "auth:refresh-token:*";
  private static final String USED_REFRESH_TOKENS = "auth:refresh-used:*";
  private static final String SESSIONS = "auth:refresh-session:*";

  @Autowired private AuthTokenService authTokenService;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private StringRedisTemplate redis;
  @Autowired private MutableClock clock;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    redis.getConnectionFactory().getConnection().serverCommands().flushAll();
  }

  private void assertRejected(Runnable call, ErrorCode expected) {
    assertThatThrownBy(call::run)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(expected);
  }

  private long ttlSecondsOfOnlyKey(String pattern) {
    String key = redis.keys(pattern).iterator().next();
    return redis.getExpire(key, TimeUnit.SECONDS);
  }

  @Test
  @DisplayName("로그인 코드 유효기간은 60초다")
  void loginCodeTtl_isSixtySeconds() {
    assertThat(AuthTokenService.LOGIN_CODE_TTL).isEqualTo(Duration.ofSeconds(60));
  }

  @Test
  @DisplayName("로그인 코드는 Redis 에 60초 TTL 로 저장한다")
  void issueLoginCode_storedWithSixtySecondTtl() {
    // when
    authTokenService.issueLoginCode(1L);

    // then: 값 자체는 위 테스트가 고정한다. 여기서는 그 TTL 을 실제로 걸었는지 보며, 하한은 느린 환경을 감안해 여유를 둔다
    assertThat(ttlSecondsOfOnlyKey(LOGIN_CODES)).isBetween(50L, 60L);
  }

  @Test
  @DisplayName("로그인 코드를 교환하면 그 사용자의 액세스 토큰과 14일 리프레시 토큰을 받고, 코드는 지워진다")
  void exchange_validCode_issuesTokensForUserAndDeletesCode() {
    // given
    String code = authTokenService.issueLoginCode(42L);

    // when
    IssuedTokens tokens = authTokenService.exchange(code);

    // then
    assertThat(jwtProvider.verify(tokens.accessToken().token())).isEqualTo(42L);
    assertThat(redis.keys(LOGIN_CODES)).isEmpty();
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
    assertThat(ttlSecondsOfOnlyKey(REFRESH_TOKENS))
        .isBetween(1_209_590L, 1_209_600L); // 14일 값 자체는 JwtPropertiesDefaultsTest 가 고정
  }

  @Test
  @DisplayName("같은 로그인 코드는 두 번 교환할 수 없다")
  void exchange_sameCodeTwice_secondRejected() {
    // given
    String code = authTokenService.issueLoginCode(42L);
    authTokenService.exchange(code);

    // when, then
    assertRejected(() -> authTokenService.exchange(code), ErrorCode.INVALID_LOGIN_CODE);
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
  }

  @Test
  @DisplayName("발급하지 않은 로그인 코드는 INVALID_LOGIN_CODE 로 거절하고 토큰을 만들지 않는다")
  void exchange_unknownCode_rejected() {
    // when, then
    assertRejected(() -> authTokenService.exchange("unknown"), ErrorCode.INVALID_LOGIN_CODE);
    assertThat(redis.keys(REFRESH_TOKENS)).isEmpty();
  }

  @Test
  @DisplayName("로그인 코드가 null 이면 INVALID_LOGIN_CODE 로 거절하고 토큰을 만들지 않는다")
  void exchange_nullCode_rejected() {
    // when, then
    assertRejected(() -> authTokenService.exchange(null), ErrorCode.INVALID_LOGIN_CODE);
    assertThat(redis.keys(REFRESH_TOKENS)).isEmpty();
  }

  @Test
  @DisplayName("리프레시 토큰을 로그인 코드로 쓸 수 없다")
  void exchange_refreshTokenAsCode_rejected() {
    // given
    String refreshToken =
        authTokenService.exchange(authTokenService.issueLoginCode(1L)).refreshToken();

    // when, then: 거절해도 리프레시 토큰은 지워지지 않고 그대로 쓸 수 있다
    assertRejected(() -> authTokenService.exchange(refreshToken), ErrorCode.INVALID_LOGIN_CODE);
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
    assertThat(jwtProvider.verify(authTokenService.reissue(refreshToken).accessToken().token()))
        .isEqualTo(1L);
  }

  @Test
  @DisplayName("재발급하면 같은 사용자의 새 토큰을 받고, 쓴 토큰은 지금 토큰에서 빠져 유예 기록(20초 TTL)으로만 남는다")
  void reissue_validToken_rotates() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();

    // when
    IssuedTokens reissued = authTokenService.reissue(oldRefresh);

    // then
    assertThat(jwtProvider.verify(reissued.accessToken().token())).isEqualTo(42L);
    assertThat(reissued.refreshToken()).isNotEqualTo(oldRefresh);
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
    assertThat(redis.keys(USED_REFRESH_TOKENS)).hasSize(1);
    assertThat(ttlSecondsOfOnlyKey(USED_REFRESH_TOKENS)).isBetween(15L, 20L);
  }

  @Test
  @DisplayName("재사용 유예시간은 20초다")
  void refreshReuseGrace_isTwentySeconds() {
    assertThat(AuthTokenService.REFRESH_REUSE_GRACE).isEqualTo(Duration.ofSeconds(20));
  }

  @Test
  @DisplayName("쓴 리프레시 토큰도 처음 바꾼 뒤 19초(유예 끝 1초 전)에는 같은 사용자의 새 토큰으로 재발급된다")
  void reissue_usedTokenOneSecondBeforeGraceEnd_succeeds() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String firstNew = authTokenService.reissue(oldRefresh).refreshToken();
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(19));

    // when
    IssuedTokens again = authTokenService.reissue(oldRefresh);

    // then
    assertThat(jwtProvider.verify(again.accessToken().token())).isEqualTo(42L);
    assertThat(again.refreshToken()).isNotIn(oldRefresh, firstNew);
  }

  @Test
  @DisplayName("쓴 리프레시 토큰은 처음 바꾼 뒤 20초 정각부터 INVALID_REFRESH_TOKEN 이고, 새 토큰은 그대로 쓸 수 있다")
  void reissue_usedTokenAtGraceEnd_rejected() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String newRefresh = authTokenService.reissue(oldRefresh).refreshToken();
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(20));

    // when, then
    assertRejected(() -> authTokenService.reissue(oldRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
    assertThat(jwtProvider.verify(authTokenService.reissue(newRefresh).accessToken().token()))
        .isEqualTo(42L);
  }

  @Test
  @DisplayName("유예 경계는 마이크로초까지 처음 바꾼 시각 + 20초다(밀리초로 잘리면 앞당겨짐)")
  void reissue_graceBoundary_keepsMicroseconds() {
    // given: .000500 에 바꿈
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    clock.setInstant(MutableClockConfig.NOW.plusNanos(500_000));
    authTokenService.reissue(oldRefresh);

    // when, then: 20.000499 는 유예 안, 20.000500 정각부터 거절
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(20).plusNanos(499_000));
    assertThat(jwtProvider.verify(authTokenService.reissue(oldRefresh).accessToken().token()))
        .isEqualTo(42L);
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(20).plusNanos(500_000));
    assertRejected(() -> authTokenService.reissue(oldRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
  }

  @Test
  @DisplayName("유예 중에 옛 토큰을 다시 써도 유예는 처음 바꾼 시각부터 20초로 늘어나지 않는다")
  void reissue_reuseWithinGrace_doesNotExtendGrace() {
    // given: 0초에 바꾸고 10초에 옛 토큰을 한 번 더 씀
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    authTokenService.reissue(oldRefresh);
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(10));
    authTokenService.reissue(oldRefresh);

    // when, then: 10초 + 20초가 아니라 0초 + 20초에 끝난다
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(20));
    assertRejected(() -> authTokenService.reissue(oldRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
  }

  @Test
  @DisplayName("유예 중 옛 토큰으로 받은 새 토큰도 다음 재발급에 쓸 수 있다")
  void reissue_tokenIssuedDuringGrace_isUsable() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    authTokenService.reissue(oldRefresh);
    String fromGrace = authTokenService.reissue(oldRefresh).refreshToken();
    clock.setInstant(MutableClockConfig.NOW.plusSeconds(60));

    // when
    IssuedTokens next = authTokenService.reissue(fromGrace);

    // then
    assertThat(jwtProvider.verify(next.accessToken().token())).isEqualTo(42L);
  }

  @Test
  @DisplayName("재발급하면 세션 유효기간이 다시 14일로 늘어난다")
  void reissue_extendsSessionTtl() {
    // given: 세션이 곧 끝나는 상태
    String refresh = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String session = redis.keys(SESSIONS).iterator().next();
    redis.expire(session, Duration.ofSeconds(100));

    // when
    authTokenService.reissue(refresh);

    // then
    assertThat(ttlSecondsOfOnlyKey(SESSIONS)).isBetween(1_209_590L, 1_209_600L);
  }

  @Test
  @DisplayName("Redis 에는 리프레시 토큰 원문을 키에도 값에도 저장하지 않는다(유예 기록 포함)")
  void reissue_doesNotStoreRawTokens() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();

    // when
    String newRefresh = authTokenService.reissue(oldRefresh).refreshToken();

    // then
    for (String key : redis.keys("auth:*")) {
      String value = redis.opsForValue().get(key);
      assertThat(key).doesNotContain(oldRefresh, newRefresh);
      assertThat(value).doesNotContain(oldRefresh, newRefresh);
    }
  }

  @Test
  @DisplayName("재발급으로 받은 새 토큰으로 로그아웃하면, 유예시간 안이어도 옛 토큰으로 재발급할 수 없다")
  void logout_withNewTokenWithinGrace_oldTokenRejected() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String newRefresh = authTokenService.reissue(oldRefresh).refreshToken();

    // when
    authTokenService.logout(newRefresh);

    // then
    assertRejected(() -> authTokenService.reissue(oldRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
    assertRejected(() -> authTokenService.reissue(newRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
    assertThat(redis.keys(SESSIONS)).isEmpty();
  }

  @Test
  @DisplayName("응답을 못 받아 옛 토큰만 가진 채 로그아웃해도 세션이 끝나, 받지 못한 새 토큰도 쓸 수 없다")
  void logout_withUsedTokenWithinGrace_endsWholeSession() {
    // given
    String oldRefresh =
        authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String lostNewRefresh = authTokenService.reissue(oldRefresh).refreshToken();

    // when
    authTokenService.logout(oldRefresh);

    // then
    assertRejected(
        () -> authTokenService.reissue(lostNewRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
    assertRejected(() -> authTokenService.reissue(oldRefresh), ErrorCode.INVALID_REFRESH_TOKEN);
  }

  @Test
  @DisplayName("재발급으로 받은 새 리프레시 토큰으로 다시 재발급할 수 있다")
  void reissue_withRotatedToken_succeeds() {
    // given
    String first = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String second = authTokenService.reissue(first).refreshToken();

    // when
    IssuedTokens third = authTokenService.reissue(second);

    // then
    assertThat(jwtProvider.verify(third.accessToken().token())).isEqualTo(42L);
  }

  @Test
  @DisplayName("리프레시 토큰이 없으면 INVALID_REFRESH_TOKEN 이고 다른 유효 토큰은 그대로다")
  void reissue_null_rejectedWithoutTouchingOthers() {
    // given
    authTokenService.exchange(authTokenService.issueLoginCode(42L));

    // when, then
    assertRejected(() -> authTokenService.reissue(null), ErrorCode.INVALID_REFRESH_TOKEN);
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
  }

  @Test
  @DisplayName("모르는 리프레시 토큰이면 INVALID_REFRESH_TOKEN 이고 다른 유효 토큰은 그대로다")
  void reissue_unknown_rejectedWithoutTouchingOthers() {
    // given
    authTokenService.exchange(authTokenService.issueLoginCode(42L));

    // when, then
    assertRejected(() -> authTokenService.reissue("unknown"), ErrorCode.INVALID_REFRESH_TOKEN);
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
  }

  @Test
  @DisplayName("로그인 코드는 리프레시 토큰으로 쓸 수 없고, 거절해도 코드는 지워지지 않는다")
  void reissue_loginCodeAsRefreshToken_rejected() {
    // given
    String code = authTokenService.issueLoginCode(1L);

    // when, then
    assertRejected(() -> authTokenService.reissue(code), ErrorCode.INVALID_REFRESH_TOKEN);
    assertThat(redis.keys(LOGIN_CODES)).hasSize(1);
  }

  @Test
  @DisplayName("로그아웃하면 그 리프레시 토큰으로 재발급할 수 없다")
  void logout_thenReissue_rejected() {
    // given
    String refresh = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();

    // when
    authTokenService.logout(refresh);

    // then
    assertThat(redis.keys(REFRESH_TOKENS)).isEmpty();
    assertThat(redis.keys(SESSIONS)).isEmpty();
    assertRejected(() -> authTokenService.reissue(refresh), ErrorCode.INVALID_REFRESH_TOKEN);
  }

  @Test
  @DisplayName("로그아웃은 멱등이다: 이미 폐기했거나 토큰이 없어도 예외 없이 끝난다")
  void logout_twiceOrWithoutToken_noError() {
    // given
    String refresh = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    authTokenService.logout(refresh);

    // when
    authTokenService.logout(refresh);
    authTokenService.logout(null);
    authTokenService.logout("");

    // then
    assertThat(redis.keys(REFRESH_TOKENS)).isEmpty();
    assertThat(redis.keys(SESSIONS)).isEmpty();
  }

  @Test
  @DisplayName("한 기기에서 로그아웃해도 같은 사용자의 다른 기기 리프레시 토큰은 그대로 쓸 수 있다")
  void logout_oneDevice_otherDeviceUnaffected() {
    // given: 같은 사용자가 두 번 로그인(기기 두 대)
    String phone = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    String laptop = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();

    // when
    authTokenService.logout(phone);

    // then
    assertThat(jwtProvider.verify(authTokenService.reissue(laptop).accessToken().token()))
        .isEqualTo(42L);
  }

  @Test
  @DisplayName("같은 리프레시 토큰으로 동시에 10번 재발급(여러 탭)하면 모두 같은 사용자의 서로 다른 새 토큰을 받고, 로그아웃 한 번에 모두 무효가 된다")
  void reissue_sameTokenConcurrently_allSucceedInOneSession() throws Exception {
    // given
    String refresh = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();

    // when
    List<Object> results = runConcurrently(() -> authTokenService.reissue(refresh));

    // then
    assertThat(countByKind(results)).containsOnlyKeys("OK").containsEntry("OK", THREADS);
    List<String> newTokens =
        results.stream().map(result -> ((IssuedTokens) result).refreshToken()).toList();
    assertThat(newTokens).doesNotHaveDuplicates().doesNotContain(refresh);
    for (Object result : results) {
      assertThat(jwtProvider.verify(((IssuedTokens) result).accessToken().token()))
          .isEqualTo(42L);
    }
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(THREADS);
    assertThat(redis.keys(SESSIONS)).hasSize(1);
  }

  @Test
  @DisplayName("동시 재발급으로 갈라진 토큰 중 하나로 로그아웃하면, 갈라진 토큰과 옛 토큰이 모두 무효가 된다")
  void logout_afterConcurrentReissue_invalidatesAllForkedTokens() throws Exception {
    // given
    String refresh = authTokenService.exchange(authTokenService.issueLoginCode(42L)).refreshToken();
    List<String> forked =
        runConcurrently(() -> authTokenService.reissue(refresh)).stream()
            .map(result -> ((IssuedTokens) result).refreshToken())
            .toList();

    // when
    authTokenService.logout(forked.get(0));

    // then
    for (String token : forked) {
      assertRejected(() -> authTokenService.reissue(token), ErrorCode.INVALID_REFRESH_TOKEN);
    }
    assertRejected(() -> authTokenService.reissue(refresh), ErrorCode.INVALID_REFRESH_TOKEN);
    assertThat(redis.keys(SESSIONS)).isEmpty();
  }

  @Test
  @DisplayName("같은 로그인 코드로 동시에 10번 교환하면 1번만 성공한다")
  void exchange_sameCodeConcurrently_onlyOneSucceeds() throws Exception {
    // given
    String code = authTokenService.issueLoginCode(42L);

    // when
    List<Object> results = runConcurrently(() -> authTokenService.exchange(code));

    // then
    assertThat(countByKind(results))
        .containsOnlyKeys("OK", ErrorCode.INVALID_LOGIN_CODE)
        .containsEntry("OK", 1)
        .containsEntry(ErrorCode.INVALID_LOGIN_CODE, THREADS - 1);
    assertThat(redis.keys(REFRESH_TOKENS)).hasSize(1);
  }

  /** 같은 작업을 THREADS 개 스레드에서 동시에 시작하고, 결과(성공 값 또는 예외)를 모은다. */
  private List<Object> runConcurrently(Callable<?> task) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(THREADS);
    CountDownLatch ready = new CountDownLatch(THREADS);
    CountDownLatch start = new CountDownLatch(1);
    List<Object> results = new CopyOnWriteArrayList<>();
    List<Future<?>> futures = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      futures.add(
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                try {
                  results.add(task.call());
                } catch (Exception e) {
                  results.add(e);
                }
                return null;
              }));
    }
    ready.await();
    start.countDown();
    for (Future<?> future : futures) {
      future.get(30, TimeUnit.SECONDS);
    }
    executor.shutdown();
    return results;
  }

  /** 결과를 종류별로 센다. 성공은 "OK", BusinessException 은 ErrorCode, 그 밖의 예외는 클래스. */
  private static Map<Object, Integer> countByKind(List<Object> results) {
    Map<Object, Integer> counts = new ConcurrentHashMap<>();
    for (Object result : results) {
      Object kind;
      if (result instanceof BusinessException e) {
        kind = e.getErrorCode();
      } else if (result instanceof Exception e) {
        kind = e.getClass();
      } else {
        kind = "OK";
      }
      counts.merge(kind, 1, Integer::sum);
    }
    return counts;
  }
}
