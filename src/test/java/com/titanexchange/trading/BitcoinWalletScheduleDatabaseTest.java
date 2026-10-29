package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titanexchange.alert.OperationalAlertMapper;
import com.titanexchange.bitcoin.*;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

class BitcoinWalletScheduleDatabaseTest extends TradingDatabaseSupport {
  @Autowired BitcoinWalletHistoryMapper history;
  @Autowired OperationalAlertMapper alerts;
  private BitcoinWalletCheckService checker;
  private BitcoinWalletCheckSchedule schedule;

  @BeforeEach
  void setupSchedule() {
    resetRows();
    checker = mock(BitcoinWalletCheckService.class);
    schedule =
        new BitcoinWalletCheckSchedule(checker, history, dataSource, transactionManager, 300);
  }

  @AfterEach
  void resetRows() {
    sql.execute("DROP TRIGGER IF EXISTS reject_wallet_alert ON exchange.operational_alerts");
    sql.execute("DROP FUNCTION IF EXISTS exchange.reject_wallet_alert()");
    sql.execute("TRUNCATE exchange.bitcoin_wallet_check_runs,exchange.operational_alerts");
    sql.execute(
        "UPDATE exchange.bitcoin_wallet_check_schedule SET"
            + " next_run_at=clock_timestamp(),unavailable_count=0,incident_status=NULL WHERE id=1");
  }

  private void due() {
    sql.execute(
        "UPDATE exchange.bitcoin_wallet_check_schedule SET next_run_at=clock_timestamp() WHERE"
            + " id=1");
  }

  private void outcome(BitcoinWalletCheck.Status status) {
    when(checker.check())
        .thenReturn(
            new BitcoinWalletCheck(
                status,
                Instant.now(),
                "검증 결과",
                null,
                BigDecimal.ONE,
                BigDecimal.ZERO,
                BigDecimal.ONE,
                BigDecimal.ZERO));
  }

  private void run(BitcoinWalletCheck.Status status) throws Exception {
    outcome(status);
    due();
    assertThat(schedule.runOnce()).isTrue();
  }

  private int countAlerts() {
    return sql.queryForObject("SELECT count(*) FROM exchange.operational_alerts", Integer.class);
  }

  @Test
  void scheduleAndIncidentSurviveRestartWithoutDuplicateAlert() throws Exception {
    run(BitcoinWalletCheck.Status.MISMATCH);
    assertThat(countAlerts()).isEqualTo(1);
    assertThat(schedule.runOnce()).isFalse();
    schedule =
        new BitcoinWalletCheckSchedule(checker, history, dataSource, transactionManager, 300);
    run(BitcoinWalletCheck.Status.MISMATCH);
    run(BitcoinWalletCheck.Status.IN_PROGRESS);
    run(BitcoinWalletCheck.Status.MISMATCH);
    assertThat(countAlerts()).isEqualTo(1);
    run(BitcoinWalletCheck.Status.MATCH);
    run(BitcoinWalletCheck.Status.MISMATCH);
    assertThat(countAlerts()).isEqualTo(2);
    assertThat(history.page(null)).hasSize(6);
    var alert = alerts.claim();
    assertThat(alert.kind()).isEqualTo("BITCOIN_WALLET_MISMATCH");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.bitcoin_wallet_check_runs WHERE id=CAST(? AS uuid)"
                    + " AND alert_enqueued",
                Integer.class,
                alert.sourceId()))
        .isEqualTo(1);
  }

  @Test
  void threeConsecutiveFailuresAlertButSetupAndInFlightDoNot() throws Exception {
    run(BitcoinWalletCheck.Status.UNAVAILABLE);
    run(BitcoinWalletCheck.Status.UNAVAILABLE);
    assertThat(countAlerts()).isZero();
    run(BitcoinWalletCheck.Status.BASELINE_REQUIRED);
    run(BitcoinWalletCheck.Status.IN_PROGRESS);
    assertThat(countAlerts()).isZero();
    run(BitcoinWalletCheck.Status.UNAVAILABLE);
    run(BitcoinWalletCheck.Status.UNAVAILABLE);
    assertThat(countAlerts()).isZero();
    run(BitcoinWalletCheck.Status.UNAVAILABLE);
    run(BitcoinWalletCheck.Status.UNAVAILABLE);
    assertThat(countAlerts()).isEqualTo(1);
    assertThat(alerts.claim().kind()).isEqualTo("BITCOIN_WALLET_UNAVAILABLE");
    run(BitcoinWalletCheck.Status.REVIEW_REQUIRED);
    assertThat(countAlerts()).isEqualTo(2);
  }

  @Test
  void alertFailureRollsBackHistoryAndDueTimeAndAnotherOwnerIsSkipped() throws Exception {
    outcome(BitcoinWalletCheck.Status.MISMATCH);
    try (var connection = dataSource.getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute("SELECT pg_advisory_xact_lock(193765,26)");
      assertThat(schedule.runOnce()).isFalse();
      verifyNoInteractions(checker);
      connection.rollback();
    }
    sql.execute(
        "CREATE FUNCTION exchange.reject_wallet_alert() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN RAISE EXCEPTION 'test failure'; END $$");
    sql.execute(
        "CREATE TRIGGER reject_wallet_alert BEFORE INSERT ON exchange.operational_alerts FOR EACH"
            + " ROW EXECUTE FUNCTION exchange.reject_wallet_alert()");
    assertThatThrownBy(() -> schedule.runOnce()).isInstanceOf(RuntimeException.class);
    assertThat(history.page(null)).isEmpty();
    assertThat(history.due()).isNotNull();
    assertThat(history.due().incidentStatus()).isNull();
    sql.execute("DROP TRIGGER reject_wallet_alert ON exchange.operational_alerts");
    assertThat(schedule.runOnce()).isTrue();
    assertThat(history.page(null)).hasSize(1);
    assertThat(countAlerts()).isEqualTo(1);
  }

  @Test
  void changedScheduleRevisionPreventsStaleResultCommit() throws Exception {
    when(checker.check())
        .thenAnswer(
            call -> {
              sql.execute(
                  "UPDATE exchange.bitcoin_wallet_check_schedule SET revision=revision+1 WHERE"
                      + " id=1");
              return new BitcoinWalletCheck(
                  BitcoinWalletCheck.Status.MISMATCH,
                  Instant.now(),
                  "stale",
                  null,
                  null,
                  null,
                  null,
                  null);
            });
    assertThatThrownBy(() -> schedule.runOnce()).isInstanceOf(IllegalStateException.class);
    assertThat(history.page(null)).isEmpty();
    assertThat(countAlerts()).isZero();
  }

  @Test
  void deliveryRetriesKeepRunRootAndUseSeparateExecutionUuids() throws Exception {
    run(BitcoinWalletCheck.Status.MISMATCH);
    var alert = alerts.claim();
    var roots = new java.util.ArrayList<String>();
    var parents = new java.util.ArrayList<String>();
    var executions = new java.util.ArrayList<String>();
    var keys = new java.util.ArrayList<String>();
    var server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/alert",
        exchange -> {
          roots.add(exchange.getRequestHeaders().getFirst("X-Root-UUID"));
          parents.add(exchange.getRequestHeaders().getFirst("X-Parent-UUID"));
          executions.add(exchange.getRequestHeaders().getFirst("X-Header-Token"));
          keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
          exchange.getRequestBody().readAllBytes();
          exchange.sendResponseHeaders(204, -1);
          exchange.close();
        });
    server.start();
    try {
      var delivery =
          new com.titanexchange.alert.OperationalAlertDelivery(
              org.springframework.web.client.RestClient.create(),
              java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/alert"),
              "");
      assertThat(delivery.send(alert)).isTrue();
      assertThat(delivery.send(alert)).isTrue();
      assertThat(roots).containsExactly(alert.sourceId(), alert.sourceId());
      assertThat(parents).containsExactly(alert.sourceId(), alert.sourceId());
      assertThat(keys).containsExactly(alert.id(), alert.id());
      assertThat(executions.get(0)).isNotEqualTo(executions.get(1));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void historyUsesStableCursorWithNoOverlap() throws Exception {
    for (int i = 0; i < 55; i++) run(BitcoinWalletCheck.Status.MATCH);
    var first = history.page(null);
    assertThat(first).hasSize(51);
    long cursor = first.get(49).sequence();
    var second = history.page(cursor);
    assertThat(second).hasSize(5);
    assertThat(second).allMatch(row -> row.sequence() < cursor);
    assertThat(countAlerts()).isZero();
  }
}
