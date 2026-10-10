package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import com.titanexchange.matching.Side;
import com.titanexchange.outbox.*;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

class OutboxDatabaseTest extends TradingDatabaseSupport {
  @Autowired OutboxStore store;
  HttpServer receiver;
  HttpClient http;
  OutboxWorker worker;
  final AtomicInteger response = new AtomicInteger(204);
  final AtomicInteger sleepMillis = new AtomicInteger();
  final AtomicInteger completed = new AtomicInteger();
  final List<String> keys = new CopyOnWriteArrayList<>();
  final List<String> statesAtReceiver = new CopyOnWriteArrayList<>();
  final List<String> uuids = new CopyOnWriteArrayList<>();
  final List<String> bodies = new CopyOnWriteArrayList<>();

  @BeforeEach
  void receiver() throws Exception {
    receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    receiver.createContext(
        "/hook",
        exchange -> {
          keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
          statesAtReceiver.add(
              sql.queryForObject(
                  "SELECT status FROM exchange.outbox WHERE delivery_key=CAST(? AS uuid)",
                  String.class,
                  exchange.getRequestHeaders().getFirst("Idempotency-Key")));
          uuids.add(exchange.getRequestHeaders().getFirst("X-Header-Token"));
          bodies.add(
              new String(
                  exchange.getRequestBody().readAllBytes(),
                  java.nio.charset.StandardCharsets.UTF_8));
          try {
            Thread.sleep(sleepMillis.get());
            if (response.get() == 302) exchange.getResponseHeaders().set("Location", "/hook");
            exchange.sendResponseHeaders(response.get(), -1);
          } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
          } finally {
            exchange.close();
            completed.incrementAndGet();
          }
        });
    receiver.start();
    http =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    var factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(Duration.ofSeconds(1));
    var sender =
        new OutboxSender(
            RestClient.builder().requestFactory(factory).build(),
            URI.create("http://127.0.0.1:" + receiver.getAddress().getPort() + "/hook"),
            "");
    worker = new OutboxWorker(store, sender, 2);
  }

  @AfterEach
  void closeReceiver() {
    worker.stop();
    receiver.stop(0);
    http.close();
  }

  OrderOutcome seed(String key) {
    return place(BUYER_ACTOR, key, Side.BUY, "100", "1");
  }

  String status() {
    return sql.queryForObject("SELECT status FROM exchange.outbox LIMIT 1", String.class);
  }

  void due() {
    sql.execute(
        "UPDATE exchange.outbox SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE"
            + " status='RETRY_WAIT'");
  }

  void expire() {
    sql.execute(
        "UPDATE exchange.outbox SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE"
            + " status='PROCESSING'");
  }

  @Test
  void sendsCommittedPayloadAndRecordsChildTraceWithoutChangingTrade() {
    var order = seed("order");
    assertThat(worker.runOnce()).isTrue();
    assertThat(status()).isEqualTo("SUCCEEDED");
    assertThat(bodies).singleElement().asString().contains(order.commandId().toString());
    assertThat(statesAtReceiver).containsExactly("PROCESSING");
    assertThat(keys).hasSize(1);
    assertThat(uuids).hasSize(1);
    assertThat(
            sql.queryForObject(
                "SELECT root_uuid::text FROM exchange.outbox_attempts", String.class))
        .isEqualTo(order.rootUuid().toString());
    assertThat(
            sql.queryForObject(
                "SELECT parent_uuid::text FROM exchange.outbox_attempts", String.class))
        .isEqualTo(order.uuid().toString());
    assertThat(sql.queryForObject("SELECT uuid::text FROM exchange.outbox_attempts", String.class))
        .isEqualTo(uuids.getFirst());
    assertThat(uuids.getFirst()).isNotEqualTo(order.uuid().toString());
    assertThat(worker.runOnce()).isFalse();
    balance(BUYER, "TQUOTE", "900", "100");
    assertLedgerAndReservations();
  }

  @Test
  void retryKeepsDeliveryKeyButChangesExecutionUuid() {
    seed("order");
    response.set(503);
    worker.runOnce();
    assertThat(status()).isEqualTo("RETRY_WAIT");
    assertThat(worker.runOnce()).isFalse();
    assertThat(
            sql.queryForObject(
                "SELECT next_attempt_at>created_at FROM exchange.outbox", Boolean.class))
        .isTrue();
    due();
    response.set(204);
    worker.runOnce();
    assertThat(status()).isEqualTo("SUCCEEDED");
    assertThat(keys).hasSize(2);
    assertThat(keys.get(0)).isEqualTo(keys.get(1));
    assertThat(uuids).doesNotHaveDuplicates();
    assertThat(count("outbox_attempts")).isEqualTo(2);
  }

  @Test
  void permanentErrorAndRetryExhaustionAreTerminal() {
    seed("order");
    response.set(400);
    worker.runOnce();
    assertThat(status()).isEqualTo("FAILED");
    assertThat(worker.runOnce()).isFalse();
    seed("second");
    sql.execute("UPDATE exchange.outbox SET max_attempts=1 WHERE status='PENDING'");
    response.set(503);
    worker.runOnce();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.outbox WHERE status='FAILED'", Integer.class))
        .isEqualTo(2);
    assertThat(count("orders")).isEqualTo(2);
  }

  @Test
  void expiredLeaseIsUnknownAndOldOwnerCannotFinishNewAttempt() {
    seed("order");
    var old = store.claim();
    expire();
    assertThat(store.recoverOneExpired()).isTrue();
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.outbox_attempts", String.class))
        .isEqualTo("UNKNOWN");
    due();
    var next = store.claim();
    assertThat(next.owner()).isNotEqualTo(old.owner());
    assertThat(store.finish(old, DeliveryResult.http(204))).isFalse();
    assertThat(store.finish(next, DeliveryResult.http(204))).isTrue();
    assertThat(status()).isEqualTo("SUCCEEDED");
  }

  @Test
  void lastExpiredAttemptStopsAutomaticRetry() {
    seed("order");
    sql.execute("UPDATE exchange.outbox SET max_attempts=1");
    store.claim();
    expire();
    store.recoverOneExpired();
    assertThat(status()).isEqualTo("FAILED");
    assertThat(store.claim()).isNull();
    assertThat(sql.queryForObject("SELECT error_code FROM exchange.outbox_attempts", String.class))
        .isEqualTo("LEASE_EXPIRED");
  }

  @Test
  void parallelClaimsDoNotOwnTheSameJob() throws Exception {
    seed("order");
    try (var executor = Executors.newFixedThreadPool(2)) {
      var barrier = new CyclicBarrier(2);
      Callable<OutboxStore.Claim> action =
          () -> {
            barrier.await();
            return store.claim();
          };
      var first = executor.submit(action);
      var second = executor.submit(action);
      var claims = new ArrayList<>(Arrays.asList(first.get(), second.get()));
      claims.removeIf(Objects::isNull);
      assertThat(claims).hasSize(1);
      store.finish(claims.getFirst(), DeliveryResult.http(204));
    }
  }

  @Test
  void timeoutAndRedirectNeverPretendSuccess() throws Exception {
    seed("timeout");
    sleepMillis.set(1500);
    worker.runOnce();
    assertThat(status()).isEqualTo("RETRY_WAIT");
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.outbox_attempts", String.class))
        .isEqualTo("UNKNOWN");
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (completed.get() < 1 && System.nanoTime() < deadline) Thread.sleep(20);
    assertThat(completed.get()).isEqualTo(1);
    due();
    sleepMillis.set(0);
    response.set(302);
    worker.runOnce();
    assertThat(status()).isEqualTo("FAILED");
    assertThat(keys).hasSize(2);
    assertThat(
            sql.queryForObject(
                "SELECT http_status FROM exchange.outbox_attempts WHERE attempt_number=2",
                Integer.class))
        .isEqualTo(302);
  }

  @Test
  void failureSavingResultLeavesLeaseForRecoveryAndSameKeyRedelivery() {
    seed("order");
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_attempt() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test result failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_attempt BEFORE UPDATE ON exchange.outbox_attempts FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_attempt()");
    try {
      assertThatThrownBy(() -> worker.runOnce()).isInstanceOf(RuntimeException.class);
    } finally {
      sql.execute("DROP TRIGGER test_fail_attempt ON exchange.outbox_attempts");
      sql.execute("DROP FUNCTION exchange.test_fail_attempt()");
    }
    assertThat(status()).isEqualTo("PROCESSING");
    expire();
    store.recoverOneExpired();
    due();
    worker.runOnce();
    assertThat(status()).isEqualTo("SUCCEEDED");
    assertThat(keys).hasSize(2);
    assertThat(keys.get(0)).isEqualTo(keys.get(1));
  }

  @Test
  void unsupportedDestinationIsRejectedWithoutNetworkRequest() {
    seed("order");
    sql.execute("UPDATE exchange.outbox SET destination='UNSUPPORTED'");
    worker.runOnce();
    assertThat(status()).isEqualTo("FAILED");
    assertThat(keys).isEmpty();
    assertThat(sql.queryForObject("SELECT error_code FROM exchange.outbox_attempts", String.class))
        .isEqualTo("INVALID_DESTINATION_OR_BODY");
  }

  @Test
  void backgroundWorkersDeliverAndStop() throws Exception {
    seed("first");
    seed("second");
    worker.start();
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < end
        && sql.queryForObject(
                "SELECT count(*) FROM exchange.outbox WHERE status='SUCCEEDED'", Integer.class)
            < 2) Thread.sleep(20);
    worker.stop();
    assertThat(worker.isRunning()).isFalse();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.outbox WHERE status='SUCCEEDED'", Integer.class))
        .isEqualTo(2);
    assertThat(keys).hasSize(2);
  }
}
