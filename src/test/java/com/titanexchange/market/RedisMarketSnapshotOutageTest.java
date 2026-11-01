package com.titanexchange.market;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@Tag("redis")
@EnabledIfEnvironmentVariable(named = "TEST_REDIS_DOWN", matches = "true")
class RedisMarketSnapshotOutageTest {
  @Test
  void stoppedRedisFallsBackToDatabase() {
    int port = Integer.parseInt(System.getenv("TEST_REDIS_PORT"));
    var options =
        ClientOptions.builder()
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(200)).build())
            .build();
    var configuration =
        LettuceClientConfiguration.builder()
            .commandTimeout(Duration.ofMillis(200))
            .clientOptions(options)
            .build();
    var connection =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration("127.0.0.1", port), configuration);
    connection.afterPropertiesSet();
    connection.start();
    try {
      var source = mock(MarketSnapshotService.class);
      when(source.read("BTC-KRW")).thenAnswer(call -> RedisMarketSnapshotCacheTest.snapshot(42));
      var cache =
          new RedisMarketSnapshotCache(
              source, new RedisMarketSnapshotStore(new StringRedisTemplate(connection)));
      assertThat(cache.read("BTC-KRW").sequence()).isEqualTo(42);
      assertThat(cache.read("BTC-KRW").sequence()).isEqualTo(42);
      verify(source, times(2)).read("BTC-KRW");
    } finally {
      connection.destroy();
    }
  }
}
