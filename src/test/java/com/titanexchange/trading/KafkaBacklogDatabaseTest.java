package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
    properties = {
      "titan.kafka.enabled=true",
      "titan.kafka.worker-enabled=false",
      "titan.kafka.pending-order-limit=1"
    })
class KafkaBacklogDatabaseTest extends TradingDatabaseSupport {
  PlaceOrder order(String key) {
    return new PlaceOrder(
        BUYER_ACTOR, key, MARKET, Side.BUY, new BigDecimal("100"), BigDecimal.ONE);
  }

  @Test
  void limitKeepsEngineAliveAllowsReplayAndCancellationThenResumes() throws Exception {
    var engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
    try {
      var first = engine.submit(order("first")).await(Duration.ofSeconds(5));
      assertThatThrownBy(() -> engine.submit(order("blocked")).await(Duration.ofSeconds(5)))
          .isInstanceOf(ExecutionException.class)
          .hasCauseInstanceOf(OrderRequestException.class)
          .hasRootCauseMessage("KAFKA_BACKLOG_FULL");
      assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
      assertThat(count("commands")).isEqualTo(1);
      assertThat(count("kafka_order_deliveries")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "900", "100");
      var replay = engine.submit(order("first")).await(Duration.ofSeconds(5));
      assertThat(replay.commandId()).isEqualTo(first.commandId());
      engine
          .submit(new CancelOrder(BUYER_ACTOR, "cancel", first.orderId()))
          .await(Duration.ofSeconds(5));
      balance(BUYER, "TQUOTE", "1000", "0");
      assertThat(count("kafka_order_deliveries")).isEqualTo(2);
      // 발송 완료를 DB에 반영하는 상황을 재현합니다. 실제 브로커 발송 검증은 별도입니다.
      sql.update("UPDATE exchange.kafka_order_deliveries SET delivered_at=CURRENT_TIMESTAMP");
      engine.submit(order("blocked")).await(Duration.ofSeconds(5));
      assertThat(count("commands")).isEqualTo(3);
      assertLedgerAndReservations();
    } finally {
      engine.stop();
    }
  }
}
