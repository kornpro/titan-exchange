package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titanexchange.kafka.*;
import com.titanexchange.matching.Side;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("kafka")
@SpringBootTest(properties = {"titan.kafka.enabled=true", "titan.kafka.worker-enabled=false"})
class KafkaOrderIntegrationTest extends TradingDatabaseSupport {
  @Autowired KafkaOrderClients clients;
  @Autowired com.titanexchange.kafka.KafkaConsumerProgress progress;
  @Autowired KafkaOrderPublisher publisher;
  @Autowired KafkaOrderReceiver receiver;
  @Autowired KafkaOrderWorker worker;

  @DynamicPropertySource
  static void broker(DynamicPropertyRegistry properties) {
    properties.add("titan.kafka.bootstrap-servers", () -> System.getenv("TEST_KAFKA_BOOTSTRAP"));
  }

  @Test
  void unknownPublicationIsRepeatedInOrderButReceiptIsAppliedOnce() throws Exception {
    place(SELLER_ACTOR, "sell", Side.SELL, "100", "1");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    try (var lease = spy(KafkaPublisherLease.acquire(dataSource));
        var producer = clients.producer()) {
      producer.initTransactions();
      // Kafka는 이미 커밋했는데 DB 완료 저장만 실패한 상황입니다.
      doThrow(new SQLException("simulated completion write loss")).when(lease).delivered(any());
      assertThatThrownBy(() -> publisher.publishOne(producer, lease))
          .isInstanceOf(SQLException.class);
    }
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL",
                Integer.class))
        .isEqualTo(2);
    try (var lease = KafkaPublisherLease.acquire(dataSource);
        var producer = clients.producer()) {
      producer.initTransactions();
      assertThat(publisher.publishOne(producer, lease)).isTrue();
      assertThat(publisher.publishOne(producer, lease)).isTrue();
      assertThat(publisher.publishOne(producer, lease)).isFalse();
    }
    int delivered = 0;
    var events = new java.util.ArrayList<KafkaOrderEvent>();
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    try (var consumer = clients.consumer()) {
      consumer.subscribe(List.of(clients.topic()));
      long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
      while (delivered < 3 && System.nanoTime() < deadline) {
        for (var record : consumer.poll(Duration.ofMillis(200))) {
          events.add(json.readValue(record.value(), KafkaOrderEvent.class));
          receiver.receive(consumer, record);
          delivered++;
        }
      }
    }
    assertThat(delivered).isEqualTo(3);
    assertThat(events.get(0).eventId()).isEqualTo(events.get(1).eventId());
    assertThat(events.get(0).publisherUuid()).isNotEqualTo(events.get(1).publisherUuid());
    assertThat(events.get(0).rootUuid()).isEqualTo(events.get(1).rootUuid());
    assertThat(count("kafka_order_receipts")).isEqualTo(2);
    assertThat(
            sql.queryForObject(
                "SELECT last_sequence FROM exchange.kafka_order_checkpoint", Long.class))
        .isEqualTo(2);
    assertThat(
            sql.queryForList(
                "SELECT command_sequence FROM exchange.kafka_order_receipts ORDER BY"
                    + " command_sequence",
                Long.class))
        .containsExactly(1L, 2L);
    // 실제 수명주기 작업자도 다음 요청을 이어 처리하는지 확인합니다.
    place(BUYER_ACTOR, "worker-order", Side.BUY, "90", "1");
    worker.start();
    try {
      long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
      while (count("kafka_order_receipts") < 3 && System.nanoTime() < deadline) Thread.sleep(50);
      assertThat(count("kafka_order_receipts")).isEqualTo(3);
    } finally {
      worker.stop();
    }
    var observed = progress.read();
    assertThat(observed.state()).isEqualTo("WITHIN_THRESHOLD");
    assertThat(observed.committed()).isPositive();
    assertThat(observed.offsetDistance()).isNotNegative();
    assertLedgerAndReservations();
  }
}
