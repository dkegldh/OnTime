package com.ontime.global.auth.token;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 리프레시 토큰과 로그인 세션을 Redis 에 보관한다. 로그인(기기)마다 세션을 하나 만들고, 그 세션의 리프레시 토큰을 재발급 때마다 바꾼다.
 *
 * <ul>
 *   <li>{@code auth:refresh-token:{SHA-256(토큰)}} → {@code {userId}:{sessionId}}, TTL 리프레시 유효기간. 지금 쓸 수 있는
 *       토큰이다.
 *   <li>{@code auth:refresh-used:{SHA-256(토큰)}} → {@code {userId}:{sessionId}:{바꾼 시각 epoch µs}}, TTL 유예시간. 방금
 *       바꾼 토큰이다. 동시 재발급이나 응답을 받지 못한 재시도를 유예시간 동안 받아 준다.
 *   <li>{@code auth:refresh-session:{sessionId}} → {@code {userId}}, TTL 리프레시 유효기간(재발급마다 연장). 로그아웃하면
 *       지워서, 그 세션에서 나온 토큰(바꾸기 전 토큰, 동시 재발급으로 갈라진 토큰 포함)을 모두 쓸 수 없게 한다.
 * </ul>
 *
 * <p>토큰 원문은 저장하지 않는다(키는 해시). 꺼내기와 유예 기록은 스크립트 하나로 원자적으로 한다. 둘 사이에 같은 토큰의 다른 요청이 끼면
 * 지금 토큰도, 유예 기록도 보지 못해 거절되기 때문이다.
 */
@Component
public class RefreshTokenStore {

  static final String USED_PREFIX = "auth:refresh-used:";
  static final String SESSION_PREFIX = "auth:refresh-session:";

  private static final int TOKEN_BYTES = 32;

  /**
   * 지금 토큰이면 꺼내며 지우고 유예 기록을 남긴 뒤 {@code userId:sessionId} 를, 방금 바꾼 토큰이면 유예 기록 {@code
   * userId:sessionId:바꾼 시각} 을, 둘 다 아니면 nil 을 돌려준다. 유예 기록은 처음 바꿀 때만 만들므로, 유예 중에 다시 써도 유예가
   * 늘어나지 않는다. 세션이 없는 이전 형식 값({@code userId} 만)은 지우기만 하고 유예 기록을 만들지 않는다.
   */
  private static final RedisScript<String> USE =
      new DefaultRedisScript<>(
          """
          local current = redis.call('GETDEL', KEYS[1])
          if current then
            if string.find(current, ':', 1, true) then
              redis.call('SET', KEYS[2], current .. ':' .. ARGV[1], 'PX', ARGV[2])
            end
            return current
          end
          return redis.call('GET', KEYS[2])
          """,
          String.class);

  private final StringRedisTemplate redis;
  private final SecureRandom random = new SecureRandom();

  public RefreshTokenStore(StringRedisTemplate redis) {
    this.redis = redis;
  }

  /**
   * 재발급에 쓴 토큰의 주인.
   *
   * @param rotatedAt 이미 바꾼 토큰이면 처음 바꾼 시각, 지금 토큰이었으면 null
   */
  public record TokenUse(Long userId, String sessionId, Instant rotatedAt) {}

  /** 새 세션을 만들고 그 세션의 첫 리프레시 토큰을 돌려준다. */
  public String issueForNewSession(Long userId, Duration validity) {
    String sessionId = UUID.randomUUID().toString();
    redis.opsForValue().set(SESSION_PREFIX + sessionId, String.valueOf(userId), validity);
    return issue(userId, sessionId, validity);
  }

  /** 세션에 새 리프레시 토큰을 만들고 세션 유효기간을 늘린다. 세션이 이미 없으면(로그아웃) 늘리지 않으므로 그 토큰은 쓸 수 없다. */
  public String issue(Long userId, String sessionId, Duration validity) {
    byte[] bytes = new byte[TOKEN_BYTES];
    random.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    redis.opsForValue().set(currentKey(token), userId + ":" + sessionId, validity);
    redis.expire(SESSION_PREFIX + sessionId, validity);
    return token;
  }

  /**
   * 재발급에 토큰을 쓴다. 지금 토큰이면 지우고 {@code now} 를 바꾼 시각으로 {@code grace} 동안 기록한다. 이미 바꾼 토큰이면 그 기록을
   * 돌려준다(유예 판정과 세션 확인은 부르는 쪽이 한다). 모르는 토큰이면 empty.
   */
  public Optional<TokenUse> use(String token, Instant now, Duration grace) {
    if (token == null || token.isBlank()) {
      return Optional.empty();
    }
    String value =
        redis.execute(
            USE,
            List.of(currentKey(token), USED_PREFIX + hash(token)),
            String.valueOf(epochMicros(now)),
            String.valueOf(grace.toMillis()));
    return parse(value);
  }

  /** 세션이 살아 있는지(로그아웃·만료 전인지). */
  public boolean isSessionActive(String sessionId) {
    return Boolean.TRUE.equals(redis.hasKey(SESSION_PREFIX + sessionId));
  }

  /**
   * 토큰이 속한 세션을 끝낸다(로그아웃). 지금 토큰이든 유예 중인 바꾼 토큰이든 세션을 찾아 지우므로, 그 세션의 다른 토큰도 모두 쓸 수 없다.
   * 모르는 토큰이면 아무것도 하지 않는다.
   *
   * <p>한계: 바꾼 지 유예시간이 지난 옛 토큰으로는 세션을 찾지 못한다(유예 기록이 없음). 재발급 응답을 받지 못한 채 유예가 지나 로그아웃하면,
   * 받지 못한 새 토큰의 세션은 만료(최대 14일)까지 남는다. 그 새 토큰은 응답에만 실렸으므로 탈취되지 않았다면 쓰일 일이 없다.
   */
  public void revokeSession(String token) {
    if (token == null || token.isBlank()) {
      return;
    }
    String usedKey = USED_PREFIX + hash(token);
    Optional<TokenUse> owner = parse(redis.opsForValue().get(currentKey(token)));
    if (owner.isEmpty()) {
      owner = parse(redis.opsForValue().get(usedKey));
    }
    owner.ifPresent(use -> redis.delete(SESSION_PREFIX + use.sessionId()));
    redis.delete(List.of(currentKey(token), usedKey));
  }

  /** 지금 쓸 수 있는 토큰의 키. 테스트가 TTL 을 확인할 때도 쓴다. */
  static String currentKey(String token) {
    return OneTimeTokenStore.keyOf(TokenType.REFRESH_TOKEN, token);
  }

  private static String hash(String token) {
    String key = currentKey(token);
    return key.substring(key.lastIndexOf(':') + 1);
  }

  /** Clock 이 마이크로초 단위라 바꾼 시각도 마이크로초로 저장해, 유예 경계가 밀리초 절사로 앞당겨지지 않게 한다. */
  private static long epochMicros(Instant instant) {
    return Math.addExact(
        Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000);
  }

  /** {@code userId:sessionId} 또는 {@code userId:sessionId:epochµs}. 형식이 다르면(이전 형식 값 포함) 모르는 토큰으로 본다. */
  private static Optional<TokenUse> parse(String value) {
    if (value == null) {
      return Optional.empty();
    }
    String[] parts = value.split(":");
    try {
      if (parts.length == 2) {
        return Optional.of(new TokenUse(Long.valueOf(parts[0]), parts[1], null));
      }
      if (parts.length == 3) {
        return Optional.of(
            new TokenUse(
                Long.valueOf(parts[0]),
                parts[1],
                Instant.EPOCH.plus(Long.parseLong(parts[2]), ChronoUnit.MICROS)));
      }
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
    return Optional.empty();
  }
}
