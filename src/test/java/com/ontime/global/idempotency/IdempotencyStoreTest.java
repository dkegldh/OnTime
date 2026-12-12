package com.ontime.global.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.TestcontainersConfiguration;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Redis 저장소의 원자적 동작. 실제 Redis. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class IdempotencyStoreTest {

  private static final String KEY = "idempotency:1:POST:/api/v1/meeting-groups:store-test";
  private static final String HASH = "hash-a";

  @Autowired private IdempotencyStore store;
  @Autowired private StringRedisTemplate redis;

  @AfterEach
  void tearDown() {
    redis.delete(KEY);
  }

  @Test
  @DisplayName("처음 건 요청은 claim 을 받고, 처리 중 표시는 60초 TTL 을 가진다 (55초 초과, 60초 이하)")
  void begin_firstRequest_claimsWithShortTtl() {
    // when
    IdempotencyStore.Begin begin = store.begin(KEY, HASH);

    // then
    assertThat(begin.claim()).isNotNull();
    assertThat(begin.existing()).isNull();
    // 초 단위로 읽으면 내림되어 바로 59 가 나오므로 밀리초로 본다
    assertThat(redis.getExpire(KEY, TimeUnit.MILLISECONDS))
        .isGreaterThan(Duration.ofSeconds(55).toMillis())
        .isLessThanOrEqualTo(Duration.ofSeconds(60).toMillis());
  }

  @Test
  @DisplayName("이미 처리 중인 키를 다시 걸면 claim 없이 처리 중 상태와 요청 해시를 돌려준다")
  void begin_inProgress_returnsExistingWithoutClaim() {
    // given
    store.begin(KEY, HASH);

    // when
    IdempotencyStore.Begin second = store.begin(KEY, HASH);

    // then
    assertThat(second.claim()).isNull();
    assertThat(second.existing().isCompleted()).isFalse();
    assertThat(second.existing().requestHash()).isEqualTo(HASH);
  }

  @Test
  @DisplayName("처리 중 표시가 다른 요청의 것으로 바뀌었으면(TTL 만료 뒤 다시 걸림) 결과를 덮어쓰지 않는다")
  void complete_markerReplaced_doesNotOverwrite() {
    // given
    IdempotencyStore.Claim stale = store.begin(KEY, HASH).claim();
    redis.delete(KEY);
    IdempotencyStore.Claim current = store.begin(KEY, HASH).claim();

    // when
    store.complete(stale, 201, "application/json", null, "{\"id\":1}");

    // then
    assertThat(redis.opsForValue().get(KEY)).isEqualTo(current.marker());
  }

  @Test
  @DisplayName("처리 중 표시가 다른 요청의 것으로 바뀌었으면 지우지 않는다")
  void release_markerReplaced_doesNotDelete() {
    // given
    IdempotencyStore.Claim stale = store.begin(KEY, HASH).claim();
    redis.delete(KEY);
    IdempotencyStore.Claim current = store.begin(KEY, HASH).claim();

    // when
    store.release(stale);

    // then
    assertThat(redis.opsForValue().get(KEY)).isEqualTo(current.marker());
  }

  @Test
  @DisplayName("자기 표시면 결과로 바꾸고, 다시 걸면 완료된 상태·본문을 돌려준다")
  void complete_ownMarker_storesResult() {
    // given
    IdempotencyStore.Claim claim = store.begin(KEY, HASH).claim();

    // when
    store.complete(claim, 201, "application/json", "/api/v1/meeting-groups/1", "{\"id\":1}");

    // then
    IdempotencyRecord stored = store.begin(KEY, HASH).existing();
    assertThat(stored.isCompleted()).isTrue();
    assertThat(stored.status()).isEqualTo(201);
    assertThat(stored.location()).isEqualTo("/api/v1/meeting-groups/1");
    assertThat(stored.body()).isEqualTo("{\"id\":1}");
  }
}
