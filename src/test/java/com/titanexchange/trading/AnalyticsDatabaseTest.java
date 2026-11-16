package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titan.analytics.core.AnalyticsEvent;
import com.titan.analytics.kafka.KafkaEventPublisher;
import com.titan.analytics.titan.TitanEvents;
import com.titanexchange.analytics.*;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class AnalyticsDatabaseTest extends TradingDatabaseSupport {
  @Autowired AnalyticsOutboxMapper analytics;

  @BeforeEach
  void enableCapture() {
    sql.execute("TRUNCATE exchange.analytics_outbox");
    sql.execute("UPDATE exchange.analytics_capture_settings SET enabled=TRUE WHERE id=1");
  }

  @AfterEach
  void disableCapture() {
    sql.execute("UPDATE exchange.analytics_capture_settings SET enabled=FALSE WHERE id=1");
    sql.execute("TRUNCATE exchange.analytics_outbox");
  }

  TitanEvents events() {
    return new TitanEvents("isolated-test-key-with-at-least-32-characters");
  }

  @Test
  void committedTradesHaveCorrectFeeCurrencyAndReplayDoesNotDuplicate() {
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.001");
    place(SELLER_ACTOR, "sell", Side.SELL, "100", "1");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThat(analytics.pendingCount()).isEqualTo(7);
    assertThat(
            sql.queryForList(
                "SELECT DISTINCT unit FROM exchange.analytics_outbox WHERE category='FEE'",
                String.class))
        .containsExactly("TQUOTE");
    assertThat(
            sql.queryForObject(
                "SELECT sum(amount) FROM exchange.analytics_outbox WHERE category='FEE'",
                BigDecimal.class))
        .isEqualByComparingTo("0.2");
    assertLedgerAndReservations();
  }

  @Test
  void failedPublishKeepsOutboxAndConfirmedPublishRemovesIt() {
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    var transaction = new TransactionTemplate(transactionManager);
    var failed =
        new AnalyticsRelay(
            analytics,
            event -> {
              throw new IllegalStateException("unavailable");
            },
            events(),
            transaction);
    assertThatThrownBy(failed::runOnce).isInstanceOf(IllegalStateException.class);
    assertThat(analytics.pendingCount()).isEqualTo(1);
    var sent = new ArrayList<AnalyticsEvent>();
    var relay = new AnalyticsRelay(analytics, sent::add, events(), transaction);
    assertThat(relay.runOnce()).isTrue();
    assertThat(relay.runOnce()).isFalse();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst().subject()).doesNotContain(BUYER_ACTOR.toString());
    assertThat(analytics.pendingCount()).isZero();
  }

  @Test
  void rolledBackTransactionDoesNotLeakEvents() {
    place(BUYER_ACTOR, "seed", Side.BUY, "100", "1");
    new TransactionTemplate(transactionManager)
        .execute(
            status -> {
              sql.execute(
                  """
                  INSERT INTO exchange.commands(id,actor_id,request_id,command_type,payload_hash,command_sequence,
                  status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)
                  SELECT gen_random_uuid(),actor_id,'rollback',command_type,payload_hash,command_sequence+100,
                  status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at
                  FROM exchange.commands LIMIT 1
                  """);
              assertThat(analytics.pendingCount()).isEqualTo(2);
              status.setRollbackOnly();
              return null;
            });
    assertThat(analytics.pendingCount()).isEqualTo(1);
  }

  @Test
  void exportsCommittedTradeToRealKafkaWhenConfigured() {
    String broker = System.getenv("ANALYTICS_KAFKA");
    Assumptions.assumeTrue(broker != null, "실제 Kafka 통합 실행에서만 검증");
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.001");
    place(SELLER_ACTOR, "integration-sell", Side.SELL, "100", "1");
    place(BUYER_ACTOR, "integration-buy", Side.BUY, "100", "1");
    try (var publisher =
        new KafkaEventPublisher(
            Map.of("bootstrap.servers", broker), System.getenv("ANALYTICS_PREFIX") + ".events")) {
      var relay =
          new AnalyticsRelay(
              analytics, publisher, events(), new TransactionTemplate(transactionManager));
      int sent = 0;
      while (relay.runOnce()) sent++;
      assertThat(sent).isEqualTo(7);
      assertThat(analytics.pendingCount()).isZero();
    }
  }
}
