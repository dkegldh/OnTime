package com.ontime.global.idempotency;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code Idempotency-Key} 상태를 Redis 에 보관한다. DB 를 쓰지 않으므로 트랜잭션을 걸지 않는다. 원자성은 {@code SET NX} 와 Lua
 * 스크립트(값이 같을 때만 바꾸기)로 얻는다.
 *
 * <ul>
 *   <li>처리 중 TTL {@link #IN_PROGRESS_TTL}: 요청 하나가 끝나기에 충분히 길고, 서버가 결과를 저장하지 못하고 죽었을 때 같은 키가
 *       오래 막히지 않을 만큼 짧게 잡는다.
 *   <li>결과 TTL {@link #RESULT_TTL}: 클라이언트가 응답을 잃고 다시 보내는 것은 보통 몇 초~몇 분 안이다. 앱을 다시 열어 재시도하는
 *       경우까지 넉넉히 하루를 둔다.
 * </ul>
 */
@Component
class IdempotencyStore {

  static final Duration IN_PROGRESS_TTL = Duration.ofSeconds(60);
  static final Duration RESULT_TTL = Duration.ofHours(24);

  private static final String KEY_PREFIX = "idempotency:";
  private static final int MAX_BEGIN_ATTEMPTS = 3;

  /** 값이 처리 중 표시 그대로일 때만 결과로 바꾼다. */
  private static final RedisScript<Long> COMPLETE =
      new DefaultRedisScript<>(
          "if redis.call('GET', KEYS[1]) == ARGV[1] then"
              + " redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3]) return 1 end return 0",
          Long.class);

  /** 값이 처리 중 표시 그대로일 때만 지운다. */
  private static final RedisScript<Long> RELEASE =
      new DefaultRedisScript<>(
          "if redis.call('GET', KEYS[1]) == ARGV[1] then"
              + " return redis.call('DEL', KEYS[1]) end return 0",
          Long.class);

  private final StringRedisTemplate redis;
  private final ObjectMapper objectMapper;

  IdempotencyStore(StringRedisTemplate redis, ObjectMapper objectMapper) {
    this.redis = redis;
    this.objectMapper = objectMapper;
  }

  /** 처리 중 표시를 건 요청이 결과를 저장하거나 표시를 지울 때 쓴다. */
  record Claim(String key, String marker) {}

  /** {@link #begin} 의 결과. {@code claim} 이 있으면 이 요청이 실행하고, {@code existing} 이 있으면 이미 있는 키다. */
  record Begin(Claim claim, IdempotencyRecord existing) {}

  static String keyOf(Long userId, String method, String path, String idempotencyKey) {
    return KEY_PREFIX + userId + ":" + method + ":" + path + ":" + idempotencyKey;
  }

  /**
   * 키가 없으면 처리 중 표시를 걸고 claim 을, 있으면 저장된 상태를 돌려준다.
   *
   * <p>{@code SET NX} 가 실패한 뒤 값을 읽는 사이에 키가 사라질 수 있다(TTL 만료, 실패한 요청의 삭제). 그때는 다시 걸어 본다.
   * {@link #MAX_BEGIN_ATTEMPTS} 번 모두 그러면 처리 중으로 돌려준다.
   */
  Begin begin(String key, String requestHash) {
    String marker =
        objectMapper.writeValueAsString(
            IdempotencyRecord.inProgress(UUID.randomUUID().toString(), requestHash));
    for (int attempt = 0; attempt < MAX_BEGIN_ATTEMPTS; attempt++) {
      Boolean acquired = redis.opsForValue().setIfAbsent(key, marker, IN_PROGRESS_TTL);
      if (Boolean.TRUE.equals(acquired)) {
        return new Begin(new Claim(key, marker), null);
      }
      String stored = redis.opsForValue().get(key);
      if (stored != null) {
        return new Begin(null, objectMapper.readValue(stored, IdempotencyRecord.class));
      }
    }
    // 걸 때마다 다른 요청이 먼저 걸고 곧바로 지운다. 같은 키를 다른 요청들이 쓰고 있는 것이므로 처리 중으로 본다.
    return new Begin(null, IdempotencyRecord.inProgress(null, requestHash));
  }

  /** 성공한 응답을 저장한다. 처리 중 표시가 이미 바뀌었으면(TTL 만료 뒤 다른 요청이 건 경우) 저장하지 않는다. */
  void complete(Claim claim, int status, String contentType, String location, String body) {
    IdempotencyRecord inProgress = objectMapper.readValue(claim.marker(), IdempotencyRecord.class);
    String result =
        objectMapper.writeValueAsString(
            inProgress.completed(status, contentType, location, body));
    redis.execute(
        COMPLETE,
        List.of(claim.key()),
        claim.marker(),
        result,
        String.valueOf(RESULT_TTL.toMillis()));
  }

  /** 실패한 요청의 처리 중 표시를 지워 같은 키로 다시 시도할 수 있게 한다. */
  void release(Claim claim) {
    redis.execute(RELEASE, List.of(claim.key()), claim.marker());
  }
}
