package com.ontime.place.client;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.place.config.PlaceSearchProperties;
import com.ontime.place.config.Sleeper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 서버 전체(모든 인스턴스)에서 Nominatim 요청을 {@code minInterval} 에 한 번으로 줄 세운다. Nominatim 이용 정책은 초당 1회다.
 *
 * <p>Redis 키 {@link #KEY} 에 "다음 요청을 보내도 되는 시각"(epoch ms)을 둔다. 요청마다 Lua 스크립트가 원자적으로 자기 순서(그 시각과
 * 지금 중 늦은 쪽)를 잡고 키를 순서 + 간격으로 옮긴다. 순서까지 {@code maxWait} 보다 오래 기다려야 하면 순서를 잡지 않고 거절한다.
 * 기다리는 시간이 정확히 {@code maxWait} 이면 기다린다.
 *
 * <ul>
 *   <li>시각은 주입받은 {@link Clock} 으로 구한다. 인스턴스 사이 시계 차이만큼 간격이 줄 수 있으나, 운영 서버는 NTP 로 맞춰 ms 단위다.
 *   <li>Redis 를 쓸 수 없으면 정책을 지킬 수 없으므로 거절한다(fail-closed).
 *   <li>순서를 잡은 뒤 요청을 보내지 못해도(대기 중 끊김) 그 순서는 비워 둔 채 지나간다. 간격이 늘어날 뿐 정책은 어기지 않는다.
 * </ul>
 */
@Component
public class NominatimRateLimiter {

  static final String KEY = "place-search:nominatim:next-slot";

  /** 기다릴 ms 를 돌려준다. {@code maxWait} 를 넘으면 -1 이고 키를 바꾸지 않는다. 키는 순서 + 간격이 지나면 사라진다. */
  private static final RedisScript<Long> RESERVE =
      new DefaultRedisScript<>(
          """
          local now = tonumber(ARGV[1])
          local interval = tonumber(ARGV[2])
          local max_wait = tonumber(ARGV[3])
          local stored = redis.call('GET', KEYS[1])
          local slot = now
          if stored then slot = math.max(now, tonumber(stored)) end
          local wait = slot - now
          if wait > max_wait then return -1 end
          redis.call('SET', KEYS[1], slot + interval, 'PX', wait + interval)
          return wait
          """,
          Long.class);

  private final StringRedisTemplate redis;
  private final Clock clock;
  private final Sleeper sleeper;
  private final Duration minInterval;
  private final Duration maxWait;

  public NominatimRateLimiter(
      StringRedisTemplate redis, Clock clock, Sleeper sleeper, PlaceSearchProperties properties) {
    this.redis = redis;
    this.clock = clock;
    this.sleeper = sleeper;
    this.minInterval = properties.nominatim().minInterval();
    this.maxWait = properties.nominatim().maxWait();
  }

  /**
   * 순서를 잡고 그때까지 기다린다.
   *
   * @throws BusinessException {@code PLACE_SEARCH_UNAVAILABLE}: {@code maxWait} 를 넘게 기다려야 함, Redis 를 쓸 수 없음,
   *     기다리는 중 스레드가 끊김
   */
  public void acquire() {
    long wait = reserve();
    if (wait < 0) {
      throw new BusinessException(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    }
    if (wait == 0) {
      return;
    }
    try {
      sleeper.sleep(Duration.ofMillis(wait));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BusinessException(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    }
  }

  private long reserve() {
    try {
      Long wait =
          redis.execute(
              RESERVE,
              List.of(KEY),
              String.valueOf(Instant.now(clock).toEpochMilli()),
              String.valueOf(minInterval.toMillis()),
              String.valueOf(maxWait.toMillis()));
      return wait == null ? -1 : wait;
    } catch (DataAccessException e) {
      throw new BusinessException(ErrorCode.PLACE_SEARCH_UNAVAILABLE);
    }
  }
}
