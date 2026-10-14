package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.titanexchange.matching.Side;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxCrashRecoveryDatabaseTest extends TradingDatabaseSupport {
  @TempDir Path directory;
  private final List<Process> children = new ArrayList<>();
  private final CountDownLatch received = new CountDownLatch(1);
  private final CountDownLatch releaseResponse = new CountDownLatch(1);
  private final CountDownLatch handlerFinished = new CountDownLatch(1);
  private final AtomicReference<Throwable> receiverFailure = new AtomicReference<>();
  private HttpServer receiver;
  private ExecutorService receiverThreads;

  @BeforeEach
  void prepareReceiverStorage() {
    // 수신 측의 업무 처리와 중복 방지 기록을 같은 트랜잭션으로 저장하는 계약입니다.
    sql.execute(
        "CREATE TABLE exchange.test_receiver_keys (delivery_key text PRIMARY KEY, body text NOT"
            + " NULL)");
    sql.execute(
        "CREATE TABLE exchange.test_receiver_business (id int PRIMARY KEY, processed int NOT"
            + " NULL)");
    sql.execute("INSERT INTO exchange.test_receiver_business VALUES (1,0)");
    sql.execute(
        "CREATE TABLE exchange.test_receiver_requests (id bigserial PRIMARY KEY,"
            + " delivery_key text, body text, root_uuid text, uuid text, parent_uuid text)");
  }

  @AfterEach
  void cleanupReceiver() throws Exception {
    for (Process child : children) {
      if (child.isAlive()) {
        child.destroyForcibly();
        assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
      }
    }
    releaseResponse.countDown();
    stopReceiver();
    sql.execute("DROP TABLE IF EXISTS exchange.test_receiver_requests");
    sql.execute("DROP TABLE IF EXISTS exchange.test_receiver_business");
    sql.execute("DROP TABLE IF EXISTS exchange.test_receiver_keys");
  }

  @Test
  void killAfterReceiverCommitRedeliversSameKeyWithoutRepeatingBusiness() throws Exception {
    var order = place(BUYER_ACTOR, "notification-crash", Side.BUY, "100", "1");
    startReceiver(true);
    Process first = startSender("first");
    assertThat(received.await(40, TimeUnit.SECONDS))
        .as("수신 측 업무 커밋: %s", Files.readString(directory.resolve("first.log")))
        .isTrue();
    assertThat(receiverFailure.get()).isNull();
    assertThat(businessCount()).isEqualTo(1);
    assertThat(status()).isEqualTo("PROCESSING");
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.outbox_attempts", String.class))
        .isEqualTo("RUNNING");

    // HTTP 성공 응답을 주기 전에 발송 JVM만 종료합니다.
    assertThat(first.isAlive()).as("실제로 종료할 발송 JVM").isTrue();
    first.destroyForcibly();
    assertThat(first.waitFor(10, TimeUnit.SECONDS)).isTrue();
    releaseResponse.countDown();
    assertThat(handlerFinished.await(5, TimeUnit.SECONDS)).isTrue();
    stopReceiver();
    startReceiver(false); // 새 HTTP 수신기도 DB에 저장한 키를 사용해야 합니다.

    // 60초 소유권 대기만 단축합니다. 만료 판정과 재시도 로직은 실제 코드를 실행합니다.
    sql.execute(
        "UPDATE exchange.outbox SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second'"
            + " WHERE status='PROCESSING'");
    Process recovered = startSender("recovered");
    assertThat(recovered.waitFor(45, TimeUnit.SECONDS)).as("복구 발송 JVM 종료").isTrue();
    assertThat(recovered.exitValue())
        .as(Files.readString(directory.resolve("recovered.log")))
        .isZero();
    assertThat(receiverFailure.get()).isNull();

    assertThat(status()).isEqualTo("SUCCEEDED");
    assertThat(
            sql.queryForList(
                "SELECT outcome FROM exchange.outbox_attempts ORDER BY attempt_number",
                String.class))
        .containsExactly("UNKNOWN", "SUCCEEDED");
    assertThat(
            sql.queryForObject(
                "SELECT error_code FROM exchange.outbox_attempts WHERE attempt_number=1",
                String.class))
        .isEqualTo("LEASE_EXPIRED");
    assertThat(
            sql.queryForObject(
                "SELECT http_status FROM exchange.outbox_attempts WHERE attempt_number=2",
                Integer.class))
        .isEqualTo(204);
    assertThat(businessCount()).isEqualTo(1);
    assertThat(count("test_receiver_keys")).isEqualTo(1);
    assertThat(count("test_receiver_requests")).isEqualTo(2);
    assertThat(
            sql.queryForObject(
                "SELECT count(DISTINCT delivery_key) FROM exchange.test_receiver_requests",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            sql.queryForObject(
                "SELECT count(DISTINCT body) FROM exchange.test_receiver_requests", Integer.class))
        .isEqualTo(1);
    assertThat(
            sql.queryForList(
                "SELECT root_uuid FROM exchange.test_receiver_requests ORDER BY id", String.class))
        .containsExactly(order.rootUuid().toString(), order.rootUuid().toString());
    assertThat(
            sql.queryForList(
                "SELECT parent_uuid FROM exchange.test_receiver_requests ORDER BY id",
                String.class))
        .containsExactly(order.uuid().toString(), order.uuid().toString());
    var executions =
        sql.queryForList(
            "SELECT uuid FROM exchange.test_receiver_requests ORDER BY id", String.class);
    assertThat(executions).hasSize(2).doesNotHaveDuplicates();
    assertThat(
            sql.queryForList(
                "SELECT uuid::text FROM exchange.outbox_attempts ORDER BY attempt_number",
                String.class))
        .containsExactlyElementsOf(executions);
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("orders")).isEqualTo(1);
    assertThat(count("outbox")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    assertLedgerAndReservations();
  }

  private void startReceiver(boolean pauseResponse) throws Exception {
    receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    receiverThreads = Executors.newSingleThreadExecutor();
    receiver.setExecutor(receiverThreads);
    receiver.createContext("/hook", exchange -> handleNotification(exchange, pauseResponse));
    receiver.start();
  }

  private void handleNotification(HttpExchange exchange, boolean pauseResponse) {
    try {
      recordDelivery(exchange);
      received.countDown();
      if (pauseResponse) {
        if (!releaseResponse.await(40, TimeUnit.SECONDS))
          throw new IllegalStateException("응답 대기 시간 초과");
        return; // 발송자가 종료되어 성공 응답은 전달하지 않습니다.
      }
      exchange.sendResponseHeaders(204, -1);
    } catch (Throwable error) {
      receiverFailure.compareAndSet(null, error);
      received.countDown();
    } finally {
      exchange.close();
      handlerFinished.countDown();
    }
  }

  private void recordDelivery(HttpExchange exchange) throws java.io.IOException {
    var headers = exchange.getRequestHeaders();
    String key = headers.getFirst("Idempotency-Key");
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            transaction -> {
              int inserted =
                  sql.update(
                      "INSERT INTO exchange.test_receiver_keys VALUES (?,?)"
                          + " ON CONFLICT DO NOTHING",
                      key,
                      body);
              String saved =
                  sql.queryForObject(
                      "SELECT body FROM exchange.test_receiver_keys WHERE delivery_key=?",
                      String.class,
                      key);
              if (!body.equals(saved)) throw new IllegalStateException("동일 키의 본문이 달라졌습니다.");
              if (inserted == 1) {
                sql.update(
                    "UPDATE exchange.test_receiver_business SET processed=processed+1 WHERE id=1");
              }
              sql.update(
                  "INSERT INTO"
                      + " exchange.test_receiver_requests(delivery_key,body,root_uuid,uuid,parent_uuid)"
                      + " VALUES (?,?,?,?,?)",
                  key,
                  body,
                  headers.getFirst("X-Root-UUID"),
                  headers.getFirst("X-Header-Token"),
                  headers.getFirst("X-Parent-UUID"));
            });
  }

  private void stopReceiver() throws Exception {
    if (receiver != null) receiver.stop(0);
    if (receiverThreads != null) {
      receiverThreads.shutdownNow();
      assertThat(receiverThreads.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    }
  }

  private Process startSender(String name) throws Exception {
    var builder =
        new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-cp",
            System.getProperty("titan.test.runtime-classpath"),
            OutboxCrashProcess.class.getName(),
            "http://127.0.0.1:" + receiver.getAddress().getPort() + "/hook");
    builder.environment().put("DB_URL", System.getenv("TEST_DB_URL"));
    builder.environment().put("DB_USER", System.getenv("TEST_DB_USER"));
    builder.environment().put("DB_PASSWORD", System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    Process child =
        builder
            .redirectErrorStream(true)
            .redirectOutput(directory.resolve(name + ".log").toFile())
            .start();
    children.add(child);
    return child;
  }

  private int businessCount() {
    return sql.queryForObject(
        "SELECT processed FROM exchange.test_receiver_business WHERE id=1", Integer.class);
  }

  private String status() {
    return sql.queryForObject("SELECT status FROM exchange.outbox", String.class);
  }
}
