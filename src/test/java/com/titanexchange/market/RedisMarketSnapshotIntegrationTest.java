package com.titanexchange.market;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@Tag("redis")
class RedisMarketSnapshotIntegrationTest {
  private LettuceConnectionFactory connection;
  private StringRedisTemplate redis;
  private RedisMarketSnapshotStore store;

  @BeforeEach
  void connect() {
    String port = System.getenv("TEST_REDIS_PORT");
    assertThat(port).as("전용 Redis 포트가 필요합니다").isNotBlank();
    connection =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration("127.0.0.1", Integer.parseInt(port)),
            LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(200)).build());
    connection.afterPropertiesSet();
    connection.start();
    redis = new StringRedisTemplate(connection);
    store = new RedisMarketSnapshotStore(redis);
    // 현재 테스트만의 키입니다. 전체 Redis를 비우는 명령은 사용하지 않습니다.
    redis.delete(
        List.of(
            "titan:market:v1:{BTC-KRW}:snapshot", "titan:market:v1:{BTC-KRW}:snapshot:watermark"));
  }

  @AfterEach
  void close() {
    if (connection != null) connection.destroy();
  }

  @Test
  void sharesSnapshotAcrossTwoCacheInstancesAndRebuildsAfterLoss() {
    var source = mock(MarketSnapshotService.class);
    when(source.read("BTC-KRW")).thenAnswer(call -> RedisMarketSnapshotCacheTest.snapshot(42));
    var first = new RedisMarketSnapshotCache(source, store);
    var second = new RedisMarketSnapshotCache(source, new RedisMarketSnapshotStore(redis));
    var saved = first.read("BTC-KRW");
    assertThat(second.read("BTC-KRW")).isEqualTo(saved);
    verify(source, times(1)).read("BTC-KRW");
    redis.delete("titan:market:v1:{BTC-KRW}:snapshot");
    assertThat(second.read("BTC-KRW").sequence()).isEqualTo(42);
    verify(source, times(2)).read("BTC-KRW");
  }

  @Test
  void largeSequenceCannotMoveBackwardEvenAfterPayloadExpiry() throws Exception {
    var latest = RedisMarketSnapshotCacheTest.snapshot(9007199254740993L);
    assertThat(store.save(latest)).isTrue();
    assertThat(store.save(RedisMarketSnapshotCacheTest.snapshot(9007199254740992L))).isFalse();
    assertThat(store.read("BTC-KRW").sequence()).isEqualTo(latest.sequence());
    Thread.sleep(1100);
    assertThat(store.read("BTC-KRW")).isNull();
    assertThat(redis.hasKey("titan:market:v1:{BTC-KRW}:snapshot")).isFalse();
    assertThat(store.save(RedisMarketSnapshotCacheTest.snapshot(9007199254740992L))).isFalse();
    assertThat(store.save(RedisMarketSnapshotCacheTest.snapshot(9007199254740994L))).isTrue();
  }

  @Test
  void laterObservationOfSameSequenceCannotBeReplacedByEarlierOne() {
    var old = RedisMarketSnapshotCacheTest.snapshot(5);
    var newer =
        new MarketSnapshotService.Snapshot(
            old.market(), List.of(), List.of(), List.of(), Instant.now(), 5);
    assertThat(store.save(newer)).isTrue();
    assertThat(store.save(old)).isFalse();
    assertThat(store.read("BTC-KRW")).isEqualTo(newer);
  }

  @Test
  void commonStoreKeepsJsonTtlAndMissingPositions() throws Exception {
    var common = new com.titanexchange.common.RedisStore(redis);
    String key = "titan:test:common:" + java.util.UUID.randomUUID();
    try {
      common.putJson(
          key, java.util.Map.of("amount", "1.000000000000000001"), Duration.ofSeconds(2));
      assertThat(common.getJson(key, java.util.Map.class))
          .containsEntry("amount", "1.000000000000000001");
      assertThat(common.getMany(List.of(key, key + ":missing"))).hasSize(2).containsNull();
      assertThat(redis.getExpire(key, java.util.concurrent.TimeUnit.MILLISECONDS))
          .isBetween(1L, 2000L);
      Thread.sleep(2100);
      assertThat(common.get(key)).isNull();
      common.put(key, "again", Duration.ofSeconds(5));
      assertThat(common.delete(key)).isTrue();
      assertThat(common.get(key)).isNull();
    } finally {
      redis.delete(key);
    }
  }
}
