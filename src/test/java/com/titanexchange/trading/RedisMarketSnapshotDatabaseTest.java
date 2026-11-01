package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.market.MarketSnapshotCache;
import com.titanexchange.matching.Side;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = "titan.market.redis-enabled=true")
@EnabledIfEnvironmentVariable(named = "TEST_REDIS_PORT", matches = ".+")
class RedisMarketSnapshotDatabaseTest extends TradingDatabaseSupport {
  @Autowired MarketSnapshotCache cache;

  @DynamicPropertySource
  static void redis(DynamicPropertyRegistry properties) {
    properties.add("spring.data.redis.port", () -> System.getenv("TEST_REDIS_PORT"));
  }

  @Test
  void committedCancellationBecomesVisibleAfterSharedCacheExpires() throws Exception {
    var engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
    try {
      var order =
          engine
              .submit(
                  new PlaceOrder(
                      BUYER_ACTOR,
                      "redis-order",
                      MARKET,
                      Side.BUY,
                      new java.math.BigDecimal("100"),
                      java.math.BigDecimal.ONE))
              .await(Duration.ofSeconds(5));
      var before = cache.read("TBASE-TQUOTE");
      assertThat(before.bids()).hasSize(1);
      engine
          .submit(new CancelOrder(BUYER_ACTOR, "redis-cancel", order.orderId()))
          .await(Duration.ofSeconds(5));
      Thread.sleep(1100);
      var after = cache.read("TBASE-TQUOTE");
      assertThat(after.bids()).isEmpty();
      assertThat(after.sequence()).isGreaterThan(before.sequence());
      assertLedgerAndReservations();
    } finally {
      engine.stop();
    }
  }
}
