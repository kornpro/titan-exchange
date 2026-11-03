package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.kafka.KafkaIncidentService;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "titan.kafka.external-alerts-enabled=true")
class KafkaIncidentDatabaseTest extends TradingDatabaseSupport {
  @Autowired KafkaIncidentService incidents;
  static final String HEALTHY = "BACKLOG_BELOW_LIMIT/WITHIN_THRESHOLD";
  static final String WARNING = "BACKLOG_FULL/WARNING";

  @BeforeEach
  @AfterEach
  void resetIncident() {
    sql.update(
        "UPDATE exchange.kafka_health_checkpoint SET incident_id=NULL,last_observed_at=NULL WHERE"
            + " id=1");
    sql.update("DELETE FROM exchange.operational_alerts WHERE kind LIKE 'KAFKA_HEALTH_%'");
    sql.update("DELETE FROM exchange.kafka_health_incidents");
  }

  @Test
  void duplicatesShareIncidentRecoveryClosesItAndNextFailureGetsNewIncident() {
    var start = Instant.parse("2026-11-03T00:00:00Z");
    incidents.observe(HEALTHY, start);
    assertThat(alerts()).isZero();
    incidents.observe(WARNING, start.plusSeconds(1));
    incidents.observe("BACKLOG_FULL/UNAVAILABLE", start.plusSeconds(2));
    // 재시도는 메모리 상태 대신 DB 사건을 재사용합니다.
    incidents.observe(WARNING, start.plusSeconds(2));
    assertThat(alerts()).isEqualTo(1);
    incidents.observe(HEALTHY, start); // 늦게 도착한 관측으로 복구 처리하지 않습니다.
    assertThat(alerts()).isEqualTo(1);
    incidents.observe(HEALTHY, start.plusSeconds(3));
    assertThat(alerts()).isEqualTo(2);
    assertThat(
            sql.queryForObject(
                "SELECT count(DISTINCT source_id) FROM exchange.operational_alerts WHERE kind LIKE"
                    + " 'KAFKA_HEALTH_%'",
                Integer.class))
        .isEqualTo(1);
    incidents.observe(WARNING, start.plusSeconds(4));
    assertThat(alerts()).isEqualTo(3);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.kafka_health_incidents", Integer.class))
        .isEqualTo(2);
  }

  @Test
  void failedAlertInsertRollsBackIncidentAndCanRetry() {
    sql.execute(
        "ALTER TABLE exchange.operational_alerts ADD CONSTRAINT reject_kafka_test CHECK(kind <>"
            + " 'KAFKA_HEALTH_ATTENTION') NOT VALID");
    var now = Instant.now();
    try {
      assertThatThrownBy(() -> incidents.observe(WARNING, now))
          .isInstanceOf(RuntimeException.class);
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.kafka_health_incidents", Integer.class))
          .isZero();
      assertThat(
              sql.queryForObject(
                  "SELECT incident_id FROM exchange.kafka_health_checkpoint WHERE id=1",
                  String.class))
          .isNull();
    } finally {
      sql.execute("ALTER TABLE exchange.operational_alerts DROP CONSTRAINT reject_kafka_test");
    }
    incidents.observe(WARNING, now);
    assertThat(alerts()).isEqualTo(1);
  }

  int alerts() {
    return sql.queryForObject(
        "SELECT count(*) FROM exchange.operational_alerts WHERE kind LIKE 'KAFKA_HEALTH_%'",
        Integer.class);
  }
}
