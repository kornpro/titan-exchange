package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.kafka.KafkaOrderClients;
import com.titanexchange.matching.Side;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("kafka")
@EnabledIfEnvironmentVariable(named = "TEST_KAFKA_DOWN", matches = "true")
@SpringBootTest(properties = {"titan.kafka.enabled=true", "titan.kafka.worker-enabled=false"})
class KafkaOrderOutageTest extends TradingDatabaseSupport {
  @Autowired KafkaOrderClients clients;
  @Autowired com.titanexchange.kafka.KafkaConsumerProgress progress;

  @DynamicPropertySource
  static void broker(DynamicPropertyRegistry properties) {
    properties.add("titan.kafka.bootstrap-servers", () -> System.getenv("TEST_KAFKA_BOOTSTRAP"));
  }

  @Test
  void brokerOutageLeavesCommittedOrderPendingForPublication() {
    place(BUYER_ACTOR, "offline", Side.BUY, "100", "1");
    var producer = clients.producer();
    try {
      assertThatThrownBy(producer::initTransactions)
          .isInstanceOf(org.apache.kafka.common.KafkaException.class);
    } finally {
      producer.close(Duration.ofSeconds(1));
    }
    assertThat(count("commands")).isEqualTo(1);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL",
                Integer.class))
        .isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    assertThat(progress.read().state()).isEqualTo("UNAVAILABLE");
    assertThat(progress.read().offsetDistance()).isNull();
    assertLedgerAndReservations();
  }
}
