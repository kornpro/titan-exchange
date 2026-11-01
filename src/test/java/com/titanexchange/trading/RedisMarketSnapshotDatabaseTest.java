package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.kafka.KafkaOrderEvent;
import com.titanexchange.kafka.KafkaOrderReceiver;
import com.titanexchange.market.MarketSnapshotCache;
import com.titanexchange.market.RedisMarketSnapshotStore;
import com.titanexchange.matching.Side;
import java.time.Duration;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "titan.market.redis-enabled=true")
@EnabledIfEnvironmentVariable(named = "TEST_REDIS_PORT", matches = ".+")
class RedisMarketSnapshotDatabaseTest extends TradingDatabaseSupport {
  @Autowired MarketSnapshotCache cache;
  @Autowired KafkaOrderReceiver receiver;
  @Autowired RedisMarketSnapshotStore store;

  @DynamicPropertySource
  static void redis(DynamicPropertyRegistry properties) {
    properties.add("spring.data.redis.port", () -> System.getenv("TEST_REDIS_PORT"));
  }

  @Test
  void kafkaCancellationRefreshesSharedCacheAndDuplicateIsSafe() throws Exception {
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
      var cancellation =
          engine
              .submit(new CancelOrder(BUYER_ACTOR, "redis-cancel", order.orderId()))
              .await(Duration.ofSeconds(5));
      long sequence =
          sql.queryForObject(
              "SELECT last_command_sequence FROM exchange.engine_state WHERE id=1", Long.class);
      var event =
          new KafkaOrderEvent(
              1,
              UUID.randomUUID(),
              sequence,
              cancellation.rootUuid(),
              UUID.randomUUID(),
              cancellation);
      Consumer<String, String> consumer = org.mockito.Mockito.mock(Consumer.class);
      var record =
          new ConsumerRecord<String, String>(
              "orders", 0, 0, "orders", JsonMapper.builder().build().writeValueAsString(event));
      receiver.receive(consumer, record);
      receiver.receive(consumer, record);
      assertThat(store.read("TBASE-TQUOTE").bids()).isEmpty();
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.kafka_order_receipts", Integer.class))
          .isEqualTo(1);
      var after = cache.read("TBASE-TQUOTE");
      assertThat(after.bids()).isEmpty();
      assertThat(after.sequence()).isGreaterThan(before.sequence());
      assertLedgerAndReservations();
    } finally {
      engine.stop();
    }
  }
}
