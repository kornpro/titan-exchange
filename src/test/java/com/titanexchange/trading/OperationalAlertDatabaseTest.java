package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import com.titanexchange.alert.*;
import com.titanexchange.matching.Side;
import java.net.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.client.RestClient;

class OperationalAlertDatabaseTest extends TradingDatabaseSupport {
  @Autowired OperationalAlertMapper alerts;

  @BeforeEach
  void clearAlerts() {
    sql.execute("TRUNCATE exchange.operational_alerts");
  }

  @AfterEach
  void removeAlerts() {
    sql.execute("TRUNCATE exchange.operational_alerts");
  }

  @Test
  void jwksCauseIsStoredOnceAndUsesExistingClaimRetry() {
    var monitor = new JwksFailureMonitor(java.time.Clock.systemUTC());
    var schedule = new JwksAlertSchedule(monitor, alerts, transactionManager);
    monitor.failed();
    monitor.failed();
    schedule.runOnce();
    assertThat(
            sql.queryForObject("SELECT count(*) FROM exchange.operational_alerts", Integer.class))
        .isZero();
    monitor.failed();
    var cause = monitor.pending();
    schedule.runOnce();
    assertThat(monitor.pending()).isNull();
    assertThat(alerts.enqueueJwksFailure(cause.toString())).isZero();
    schedule.runOnce();
    var alert = alerts.claim();
    assertThat(alert.kind()).isEqualTo("JWKS_FETCH_FAILURE");
    assertThat(alert.sourceId()).isEqualTo(cause.toString());
    assertThat(alerts.claim()).isNull();
  }

  @Test
  void jwksStoreFailureRetainsPendingCauseForRetry() {
    var monitor = new JwksFailureMonitor(java.time.Clock.systemUTC());
    monitor.failed();
    monitor.failed();
    monitor.failed();
    var cause = monitor.pending();
    var failing = org.mockito.Mockito.mock(OperationalAlertMapper.class);
    org.mockito.Mockito.when(failing.enqueueJwksFailure(cause.toString()))
        .thenThrow(new IllegalStateException("test"));
    var schedule = new JwksAlertSchedule(monitor, failing, transactionManager);
    assertThatThrownBy(schedule::runOnce).isInstanceOf(IllegalStateException.class);
    assertThat(monitor.pending()).isEqualTo(cause);
    new JwksAlertSchedule(monitor, alerts, transactionManager).runOnce();
    assertThat(monitor.pending()).isNull();
  }

  void batch() {
    sql.execute(
        "INSERT INTO"
            + " exchange.balance_check_batches(id,status,started_at,last_progress_at,checked_count,mismatch_count,error_count,root_uuid)"
            + " VALUES (gen_random_uuid(),'RUNNING',CURRENT_TIMESTAMP-INTERVAL '10"
            + " minutes',CURRENT_TIMESTAMP-INTERVAL '5 minutes',2,1,1,gen_random_uuid())");
  }

  @Test
  void detectsEachCauseOnceAndDoesNotMistakeRecentProgressForStall() {
    batch();
    place(BUYER_ACTOR, "alert-source", Side.BUY, "100", "1");
    assertThat(alerts.detect(300)).isEqualTo(3);
    assertThat(alerts.detect(300)).isZero();
    sql.execute("UPDATE exchange.outbox SET status='FAILED',completed_at=CURRENT_TIMESTAMP");
    assertThat(alerts.detect(300)).isEqualTo(1);
    sql.execute("TRUNCATE exchange.operational_alerts");
    sql.execute("UPDATE exchange.balance_check_batches SET last_progress_at=CURRENT_TIMESTAMP");
    assertThat(alerts.detect(300)).isEqualTo(3);
    assertThat(sql.queryForList("SELECT kind FROM exchange.operational_alerts", String.class))
        .doesNotContain("BALANCE_CHECK_STALLED");
  }

  @Test
  void abandonedClaimIsRetriedAndOldAttemptCannotFinishNewAttempt() {
    batch();
    alerts.detect(300);
    var first = alerts.claim();
    var second = alerts.claim();
    var third = alerts.claim();
    assertThat(Set.of(first.id(), second.id(), third.id())).hasSize(3);
    assertThat(alerts.claim()).isNull();
    sql.update(
        "UPDATE exchange.operational_alerts SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1"
            + " second' WHERE id=CAST(? AS uuid)",
        first.id());
    var retry = alerts.claim();
    assertThat(retry.id()).isEqualTo(first.id());
    assertThat(retry.attemptCount()).isEqualTo(2);
    assertThat(alerts.finish(first)).isZero();
    assertThat(alerts.finish(retry)).isEqualTo(1);
    assertThat(alerts.finish(retry)).isZero();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "OUTBOX_FAILED",
        "TRANSFER_CHECK_STALLED",
        "JWKS_FETCH_FAILURE",
        "KAFKA_HEALTH_ATTENTION",
        "KAFKA_HEALTH_RECOVERED"
      })
  void localReceiverSeesStableKeyAndBodyButNewExecutionUuidOnRetry(String kind) throws Exception {
    sql.update(
        "INSERT INTO exchange.operational_alerts(kind,source_id) VALUES (?,gen_random_uuid())",
        kind);
    var keys = new CopyOnWriteArrayList<String>();
    var uuids = new CopyOnWriteArrayList<String>();
    var bodies = new CopyOnWriteArrayList<String>();
    var attempts = new CopyOnWriteArrayList<Integer>();
    var response = new AtomicInteger(503);
    var receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    receiver.createContext(
        "/alert",
        exchange -> {
          keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
          uuids.add(exchange.getRequestHeaders().getFirst("X-Header-Token"));
          bodies.add(
              new String(
                  exchange.getRequestBody().readAllBytes(),
                  java.nio.charset.StandardCharsets.UTF_8));
          attempts.add(
              sql.queryForObject(
                  "SELECT attempt_count FROM exchange.operational_alerts", Integer.class));
          exchange.sendResponseHeaders(response.get(), -1);
          exchange.close();
        });
    receiver.start();
    try {
      var delivery =
          new OperationalAlertDelivery(
              RestClient.create(),
              URI.create("http://127.0.0.1:" + receiver.getAddress().getPort() + "/alert"),
              "");
      var schedule = new OperationalAlertSchedule(alerts, delivery, transactionManager, 300);
      schedule.runOnce();
      schedule.runOnce();
      assertThat(keys).hasSize(1);
      sql.execute(
          "UPDATE exchange.operational_alerts SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1"
              + " second'");
      response.set(204);
      // 새 작업 객체도 DB에 남은 미전송 경보를 이어서 처리합니다.
      new OperationalAlertSchedule(alerts, delivery, transactionManager, 300).runOnce();
      schedule.runOnce();
      assertThat(keys).hasSize(2);
      assertThat(keys.get(0)).isEqualTo(keys.get(1));
      assertThat(bodies.get(0)).isEqualTo(bodies.get(1));
      assertThat(uuids.get(0)).isNotEqualTo(uuids.get(1));
      assertThat(attempts).containsExactly(1, 2);
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.operational_alerts WHERE sent_at IS NOT NULL",
                  Integer.class))
          .isEqualTo(1);
    } finally {
      receiver.stop(0);
    }
  }
}
