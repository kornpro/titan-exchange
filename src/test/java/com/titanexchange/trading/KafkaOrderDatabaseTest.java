package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.kafka.*;
import com.titanexchange.matching.Side;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"titan.kafka.enabled=true", "titan.kafka.worker-enabled=false"})
class KafkaOrderDatabaseTest extends TradingDatabaseSupport {
  @Autowired KafkaOrderMapper messages;
  @Autowired KafkaOrderInbox inbox;

  @Test
  void recordsKafkaWorkAtomicallyAndDoesNotDuplicateOnRequestReplay() {
    place(BUYER_ACTOR, "one", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "one", Side.BUY, "100", "1");
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("kafka_order_deliveries")).isEqualTo(1);
    assertThat(messages.head().commandSequence()).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void deliveryInsertFailureRollsBackOrderAndBalance() {
    sql.execute(
        "ALTER TABLE exchange.kafka_order_deliveries ADD CONSTRAINT test_reject_delivery"
            + " CHECK(command_sequence<0) NOT VALID");
    try {
      assertThatThrownBy(() -> place(BUYER_ACTOR, "rollback", Side.BUY, "100", "1"))
          .isInstanceOf(RuntimeException.class);
      assertThat(count("commands")).isZero();
      assertThat(count("outbox")).isZero();
      balance(BUYER, "TQUOTE", "1000", "0");
    } finally {
      sql.execute(
          "ALTER TABLE exchange.kafka_order_deliveries DROP CONSTRAINT test_reject_delivery");
    }
  }

  @Test
  void receiptRejectsReusedIdsAndUnknownOldEventsWithoutAdvancingCheckpoint() {
    var result = place(BUYER_ACTOR, "one", Side.BUY, "100", "1");
    UUID id = UUID.randomUUID();
    var event = new KafkaOrderEvent(1, id, 10, result.rootUuid(), UUID.randomUUID(), result);
    assertThat(inbox.receive(event)).isTrue();
    assertThat(inbox.receive(event)).isFalse();
    assertThatThrownBy(
            () ->
                inbox.receive(
                    new KafkaOrderEvent(1, id, 11, result.rootUuid(), UUID.randomUUID(), result)))
        .hasMessage("EVENT_ID_REUSED_WITH_DIFFERENT_RESULT");
    assertThatThrownBy(
            () ->
                inbox.receive(
                    new KafkaOrderEvent(
                        1, UUID.randomUUID(), 9, result.rootUuid(), UUID.randomUUID(), result)))
        .hasMessage("ORDER_EVENT_SEQUENCE_REVERSED");
    assertThat(count("kafka_order_receipts")).isEqualTo(1);
    assertThat(
            sql.queryForObject(
                "SELECT last_sequence FROM exchange.kafka_order_checkpoint", Long.class))
        .isEqualTo(10);
  }

  @Test
  void secondPublisherCannotOwnSameDatabase() throws Exception {
    try (var lease = KafkaPublisherLease.acquire(dataSource)) {
      assertThatThrownBy(() -> KafkaPublisherLease.acquire(dataSource))
          .hasMessage("KAFKA_PUBLISHER_ALREADY_OWNED");
    }
    try (var next = KafkaPublisherLease.acquire(dataSource)) {
      assertThat(next).isNotNull();
    }
  }
}
