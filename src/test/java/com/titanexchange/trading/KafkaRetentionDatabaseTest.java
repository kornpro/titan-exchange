package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.kafka.*;
import com.titanexchange.matching.Side;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
    properties = {
      "titan.kafka.enabled=true",
      "titan.kafka.worker-enabled=false",
      "titan.kafka.retention-dry-run=false"
    })
class KafkaRetentionDatabaseTest extends TradingDatabaseSupport {
  @Autowired KafkaRetentionService retention;
  @Autowired KafkaRetentionMapper retentionMapper;
  @Autowired KafkaOrderInbox inbox;
  @Autowired KafkaOrderMapper messages;
  KafkaOrderEvent replay;

  @BeforeEach
  void prepareRecords() {
    sql.execute("TRUNCATE exchange.kafka_retention_runs");
    for (int i = 1; i <= 5; i++) {
      var result = place(BUYER_ACTOR, "retention-" + i, Side.BUY, "1", "1");
      UUID eventId =
          sql.queryForObject(
              "SELECT outbox_id FROM exchange.kafka_order_deliveries WHERE command_sequence=?",
              UUID.class,
              i);
      var event = new KafkaOrderEvent(1, eventId, i, result.rootUuid(), UUID.randomUUID(), result);
      if (i != 2) inbox.receive(event); // 2번은 수신하지 않았습니다.
      if (i == 1) replay = event;
    }
    sql.update(
        "UPDATE exchange.kafka_order_deliveries SET delivered_at=CURRENT_TIMESTAMP-INTERVAL '40"
            + " days' WHERE command_sequence<>3");
    sql.update(
        "UPDATE exchange.kafka_order_receipts SET received_at=CURRENT_TIMESTAMP-INTERVAL '40 days'"
            + " WHERE command_sequence<>4");
  }

  @Test
  void deletesOnlyOldConfirmedDeliveryAndPreservesReplayAndLatestSequence() {
    assertThat(retention.preview().candidates()).isEqualTo(1);
    assertThat(retention.runBatch()).isEqualTo(1);
    assertThat(
            sql.queryForList(
                "SELECT command_sequence FROM exchange.kafka_order_deliveries ORDER BY"
                    + " command_sequence",
                Long.class))
        .containsExactly(2L, 3L, 4L, 5L);
    assertThat(inbox.receive(replay)).isFalse();
    assertThat(count("orders")).isEqualTo(5);
    assertThat(retention.runBatch()).isZero();
    assertLedgerAndReservations();
  }

  @Test
  void dryRunDoesNotDeleteAndAuditFailureRollsBackDeletion() {
    var previewOnly = new KafkaRetentionService(retentionMapper, 30, true);
    assertThat(previewOnly.runBatch()).isEqualTo(1);
    assertThat(count("kafka_order_deliveries")).isEqualTo(5);
    sql.execute(
        "ALTER TABLE exchange.kafka_retention_runs ADD CONSTRAINT reject_retention_test CHECK"
            + " (dry_run) NOT VALID");
    try {
      assertThatThrownBy(retention::runBatch).isInstanceOf(RuntimeException.class);
      assertThat(count("kafka_order_deliveries")).isEqualTo(5);
    } finally {
      sql.execute(
          "ALTER TABLE exchange.kafka_retention_runs DROP CONSTRAINT reject_retention_test");
    }
  }
}
