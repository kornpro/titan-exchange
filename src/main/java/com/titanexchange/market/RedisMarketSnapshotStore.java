package com.titanexchange.market;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.common.RedisStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Redis 접속·JSON·순번 비교만 담당합니다. 잔고나 주문 처리는 알지 못합니다. */
@Component
@ConditionalOnProperty(name = "titan.market.redis-enabled", havingValue = "true")
public class RedisMarketSnapshotStore {
  private final RedisStore redis;
  private final JsonMapper json = JsonSupport.mapper();
  private final DefaultRedisScript<Long> save = new DefaultRedisScript<>();

  public RedisMarketSnapshotStore(StringRedisTemplate redis) {
    this.redis = new RedisStore(redis);
    save.setLocation(new ClassPathResource("redis/market-snapshot.lua"));
    save.setResultType(Long.class);
  }

  public MarketSnapshotService.Snapshot read(String symbol) {
    String value = redis.get(key(symbol));
    if (value == null) return null;
    var snapshot = json.readValue(value, MarketSnapshotService.Snapshot.class);
    if (snapshot == null
        || snapshot.market() == null
        || snapshot.observedAt() == null
        || snapshot.sequence() < 0
        || !symbol.equals(snapshot.market().symbol())
        || !fresh(snapshot)) return null;
    return snapshot;
  }

  public boolean save(MarketSnapshotService.Snapshot snapshot) {
    long remaining = 1000 - Duration.between(snapshot.observedAt(), Instant.now()).toMillis();
    if (remaining <= 0 || remaining > 1000 || snapshot.sequence() < 0) return false;
    String key = key(snapshot.market().symbol());
    // 같은 순번의 재조회도 관측 시각이 이전인 결과로 되돌리지 않습니다.
    String version =
        String.format(
            Locale.ROOT,
            "%020d:%020d:%09d",
            snapshot.sequence(),
            snapshot.observedAt().getEpochSecond(),
            snapshot.observedAt().getNano());
    return Long.valueOf(1)
        .equals(
            redis.execute(
                save,
                List.of(key, key + ":watermark"),
                version,
                json.writeValueAsString(snapshot),
                Long.toString(remaining)));
  }

  public static boolean fresh(MarketSnapshotService.Snapshot snapshot) {
    long age = Duration.between(snapshot.observedAt(), Instant.now()).toMillis();
    return age >= 0 && age < 1000;
  }

  private String key(String symbol) {
    return "titan:market:v1:{" + symbol + "}:snapshot";
  }
}
