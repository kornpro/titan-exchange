package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.alert.OperationalAlertMapper;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class TransferBatchAlertDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(92), PRINCIPAL = uuid(91);
  @Autowired OperationalAlertMapper alerts;

  @BeforeEach
  void setup() {
    sql.execute("TRUNCATE exchange.operational_alerts");
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','test','alert-admin')",
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'operator')",
        ADMIN,
        PRINCIPAL);
  }

  @AfterEach
  void cleanup() {
    sql.execute("TRUNCATE exchange.operational_alerts");
  }

  UUID batch(String status, boolean issues) {
    UUID id = UUID.randomUUID();
    sql.update(
        "INSERT INTO"
            + " exchange.transfer_check_batches(id,admin_id,request_id,kind,from_time,to_time,status,created_at,completed_at,checked_count,mismatch_count,error_count,root_uuid)"
            + " VALUES(?,?,gen_random_uuid(),'DEPOSIT',CURRENT_TIMESTAMP-INTERVAL '1"
            + " day',CURRENT_TIMESTAMP,?,CURRENT_TIMESTAMP-INTERVAL '10 minutes', CASE WHEN ? IN"
            + " ('COMPLETED','WITH_ERRORS') THEN CURRENT_TIMESTAMP ELSE NULL"
            + " END,?,?,?,gen_random_uuid())",
        id,
        ADMIN,
        status,
        status,
        issues ? 2 : 0,
        issues ? 1 : 0,
        issues ? 1 : 0);
    return id;
  }

  @Test
  void detectsThreeCausesOnceAndKeepsHistoricalAlertAfterProgressResumes() {
    UUID id = batch("RUNNING", true);
    assertThat(alerts.detect(300)).isEqualTo(3);
    assertThat(alerts.detect(300)).isZero();
    assertThat(sql.queryForList("SELECT kind FROM exchange.operational_alerts", String.class))
        .containsExactlyInAnyOrder(
            "TRANSFER_MISMATCH", "TRANSFER_CHECK_ERROR", "TRANSFER_CHECK_STALLED");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.operational_alerts WHERE source_id=?",
                Integer.class,
                id))
        .isEqualTo(3);
    sql.update(
        "UPDATE exchange.transfer_check_batches SET last_progress_at=clock_timestamp() WHERE id=?",
        id);
    assertThat(alerts.detect(300)).isZero();
    assertThat(count("operational_alerts")).isEqualTo(3);
    // 현재 조건만 다시 검출해도 최근 진행을 정체로 보지 않습니다.
    sql.execute("TRUNCATE exchange.operational_alerts");
    assertThat(alerts.detect(300)).isEqualTo(2);
    assertThat(sql.queryForList("SELECT kind FROM exchange.operational_alerts", String.class))
        .doesNotContain("TRANSFER_CHECK_STALLED");
  }

  @Test
  void queuedBatchCrossesExactThresholdAndCompletedBatchNeverStalls() {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            tx -> {
              UUID id = batch("QUEUED", false);
              sql.update(
                  "UPDATE exchange.transfer_check_batches SET created_at=CURRENT_TIMESTAMP-INTERVAL"
                      + " '299 seconds' WHERE id=?",
                  id);
              assertThat(alerts.detect(300)).isZero();
              sql.update(
                  "UPDATE exchange.transfer_check_batches SET created_at=CURRENT_TIMESTAMP-INTERVAL"
                      + " '300 seconds' WHERE id=?",
                  id);
              assertThat(alerts.detect(300)).isEqualTo(1);
              sql.execute("TRUNCATE exchange.operational_alerts");
              sql.update(
                  "UPDATE exchange.transfer_check_batches SET"
                      + " status='COMPLETED',completed_at=CURRENT_TIMESTAMP WHERE id=?",
                  id);
              assertThat(alerts.detect(300)).isZero();
            });
  }

  @Test
  void completedErrorsAreReportedWithoutStallAndNewBatchHasItsOwnAlerts() {
    batch("WITH_ERRORS", true);
    assertThat(alerts.detect(300)).isEqualTo(2);
    batch("WITH_ERRORS", true);
    assertThat(alerts.detect(300)).isEqualTo(2);
    assertThat(count("operational_alerts")).isEqualTo(4);
    assertThat(sql.queryForList("SELECT kind FROM exchange.operational_alerts", String.class))
        .doesNotContain("TRANSFER_CHECK_STALLED");
  }

  @Test
  void concurrentDetectionDoesNotCreateDuplicateAlerts() throws Exception {
    batch("RUNNING", true);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(() -> alerts.detect(300));
      var second = pool.submit(() -> alerts.detect(300));
      assertThat(first.get(10, TimeUnit.SECONDS) + second.get(10, TimeUnit.SECONDS)).isEqualTo(3);
      assertThat(count("operational_alerts")).isEqualTo(3);
    }
  }
}
