package com.ontime.global.auth.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 사용자 id에 묶인 1회용 토큰(로그인 코드, 리프레시 토큰)을 Redis 에 보관한다.
 *
 * <ul>
 *   <li>토큰: {@link SecureRandom} 256비트, base64url(패딩 없음, 43자)
 *   <li>키: {@code {prefix}{SHA-256(토큰) hex}} → 사용자 id, TTL. Redis 가 유출돼도 저장된 값으로는 토큰을 쓸 수 없도록 원문을
 *       저장하지 않는다.
 *   <li>꺼내기는 {@code GETDEL} 한 번으로 한다. 같은 토큰으로 동시에 꺼내도 하나만 값을 받는다.
 * </ul>
 */
@Component
public class OneTimeTokenStore {

  private static final int TOKEN_BYTES = 32;

  private final StringRedisTemplate redis;
  private final SecureRandom random = new SecureRandom();

  public OneTimeTokenStore(StringRedisTemplate redis) {
    this.redis = redis;
  }

  /** 새 토큰을 만들어 {@code ttl} 동안 보관하고 원문을 돌려준다. */
  public String issue(TokenType type, Long userId, Duration ttl) {
    byte[] bytes = new byte[TOKEN_BYTES];
    random.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    redis.opsForValue().set(keyOf(type, token), String.valueOf(userId), ttl);
    return token;
  }

  /** 토큰을 꺼내며 지운다. 없거나 만료됐거나 이미 꺼냈으면 empty. */
  public Optional<Long> consume(TokenType type, String token) {
    if (token == null || token.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(redis.opsForValue().getAndDelete(keyOf(type, token)))
        .map(Long::valueOf);
  }

  /** 토큰을 지운다. 없어도 된다. */
  public void revoke(TokenType type, String token) {
    if (token == null || token.isBlank()) {
      return;
    }
    redis.delete(keyOf(type, token));
  }

  /** 저장 키. 테스트가 TTL 을 확인할 때도 쓴다. */
  static String keyOf(TokenType type, String token) {
    return type.keyPrefix() + sha256Hex(token);
  }

  private static String sha256Hex(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.", e);
    }
  }
}
