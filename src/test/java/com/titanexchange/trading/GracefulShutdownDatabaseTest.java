package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class GracefulShutdownDatabaseTest extends TradingDatabaseSupport {
  @TempDir Path directory;
  private final List<Process> children = new ArrayList<>();

  @AfterEach
  void cleanupChildren() throws Exception {
    for (Process child : children) {
      if (child.isAlive()) {
        child.destroyForcibly();
        assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
      }
    }
  }

  @Test
  void sigtermCompletesActiveHttpOrderAndRestartReturnsSameResult() throws Exception {
    sql.update("UPDATE exchange.principals SET issuer=?", OrderApiDatabaseTest.ISSUER);
    place(SELLER_ACTOR, "maker", Side.SELL, "100", "1");
    Path first = Files.createDirectory(directory.resolve("first"));
    Process child = start(first, "pause");
    try (var http = HttpClient.newHttpClient()) {
      var ready =
          http.send(
              request(first, "/actuator/health/readiness", null, 5),
              HttpResponse.BodyHandlers.ofString());
      assertThat(ready.statusCode()).isEqualTo(200);
      var active =
          http.sendAsync(
              request(first, "/v1/orders", order("active"), 15),
              HttpResponse.BodyHandlers.ofString());
      waitFor(child, first, () -> Files.exists(first.resolve("at-commit")));
      assertThat(count("trades")).isZero();
      child.destroy(); // macOS/Linux: 직접 시작한 이 JVM에만 SIGTERM 전송
      waitFor(
          child,
          first,
          () ->
              Files.readString(first.resolve("output.log"))
                  .contains("Commencing graceful shutdown"));
      assertThat(child.isAlive()).isTrue();
      assertThat(active.isDone()).isFalse();
      // 새 연결은 접수를 중단해야 합니다. 연결 거절 또는 503 모두 허용합니다.
      try (var fresh = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build()) {
        try {
          var rejected =
              fresh.send(
                  request(first, "/v1/orders", order("late"), 2),
                  HttpResponse.BodyHandlers.ofString());
          assertThat(rejected.statusCode()).isEqualTo(503);
        } catch (IOException expected) {
          // Tomcat이 listener를 닫으면 HTTP 응답 없이 연결이 실패합니다.
        }
      }
      Files.writeString(first.resolve("release"), "continue");
      var result = active.get(15, TimeUnit.SECONDS);
      assertThat(result.statusCode()).isEqualTo(200);
      var json = JsonMapper.builder().build();
      assertThat(json.readTree(result.body()).path("status").asString()).isEqualTo("FILLED");
      assertThat(child.waitFor(35, TimeUnit.SECONDS)).as("SIGTERM 정상 종료 완료").isTrue();
      assertThat(Files.readString(first.resolve("output.log")))
          .contains("Graceful shutdown complete");
      assertThat(
              sql.queryForObject(
                  "SELECT owner_uuid FROM exchange.engine_state WHERE id=1", String.class))
          .isNull();
      assertThat(count("commands")).isEqualTo(2);
      assertThat(count("trades")).isEqualTo(1);
      assertThat(count("outbox")).isEqualTo(2);
      balance(BUYER, "TQUOTE", "900", "0");
      balance(BUYER, "TBASE", "1", "0");
      balance(SELLER, "TQUOTE", "100", "0");
      balance(SELLER, "TBASE", "9", "0");
      assertLedgerAndReservations();
      Path second = Files.createDirectory(directory.resolve("second"));
      Process restarted = start(second, "normal");
      var replay =
          http.send(
              request(second, "/v1/orders", order("active"), 15),
              HttpResponse.BodyHandlers.ofString());
      assertThat(replay.statusCode()).isEqualTo(200);
      assertThat(json.readTree(replay.body())).isEqualTo(json.readTree(result.body()));
      assertThat(count("commands")).isEqualTo(2);
      assertThat(count("trades")).isEqualTo(1);
      assertLedgerAndReservations();
      restarted.destroy();
      assertThat(restarted.waitFor(35, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void httpShutdownTimeoutStillAllowsActiveCommitToFinish() throws Exception {
    verifyTimeoutRecovery(ShutdownEnd.COMMIT);
  }

  @Test
  void forcedExitAfterHttpShutdownTimeoutRollsBackAndSameKeyCanBeRetried() throws Exception {
    verifyTimeoutRecovery(ShutdownEnd.FORCE_EXIT);
  }

  @Test
  void engineStopTimeoutExitsWithoutCommittingAndRestartRecovers() throws Exception {
    verifyTimeoutRecovery(ShutdownEnd.ENGINE_TIMEOUT);
  }

  private enum ShutdownEnd {
    COMMIT,
    FORCE_EXIT,
    ENGINE_TIMEOUT
  }

  private void verifyTimeoutRecovery(ShutdownEnd ending) throws Exception {
    boolean rolledBack = ending != ShutdownEnd.COMMIT;
    sql.update("UPDATE exchange.principals SET issuer=?", OrderApiDatabaseTest.ISSUER);
    place(SELLER_ACTOR, "maker", Side.SELL, "100", "1");
    int originalLedgerRows = count("ledger_entries");
    Path first = Files.createDirectory(directory.resolve("timed-out"));
    Process child =
        start(first, ending == ShutdownEnd.ENGINE_TIMEOUT ? "engine-timeout" : "timeout");
    try (var http = HttpClient.newHttpClient()) {
      var active =
          http.sendAsync(
              request(first, "/v1/orders", order("active"), 15),
              HttpResponse.BodyHandlers.ofString());
      waitFor(child, first, () -> Files.exists(first.resolve("at-commit")));
      child.destroy();
      // HTTP 대기 단계를 넘어 엔진 stop에 도달했지만 거래는 아직 커밋하지 않았습니다.
      waitFor(child, first, () -> Files.exists(first.resolve("engine-stopping")));
      assertThat(Files.readString(first.resolve("output.log")))
          .contains(
              "Shutdown phase "
                  + org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle
                      .SMART_LIFECYCLE_PHASE)
          .contains("still running after timeout of 1000ms");
      assertThat(child.isAlive()).isTrue();
      assertThat(count("commands")).isEqualTo(1);
      assertThat(count("trades")).isZero();
      assertThat(
              sql.queryForObject(
                  "SELECT owner_uuid FROM exchange.engine_state WHERE id=1", String.class))
          .isNotNull();
      var competitor = new TradingEngine(service, dataSource, 10, false);
      try {
        assertThatThrownBy(competitor::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("ENGINE_ALREADY_OWNED");
      } finally {
        competitor.stop();
      }
      if (ending == ShutdownEnd.FORCE_EXIT) {
        child.destroyForcibly();
      } else if (ending == ShutdownEnd.COMMIT) {
        Files.writeString(first.resolve("release"), "continue");
      }
      // ENGINE_TIMEOUT은 강제 종료나 커밋 해제 없이 실제 20초 대기 초과를 기다립니다.
      assertThat(child.waitFor(40, TimeUnit.SECONDS)).isTrue();
      if (ending == ShutdownEnd.ENGINE_TIMEOUT) {
        assertThat(Files.readString(first.resolve("output.log")))
            .contains("거래 스레드 종료를 확인하지 못했습니다. 소유권은 아직 반환하지 않습니다.");
      }
      // 종료 제한 초과 시 HTTP 응답 여부는 금융 결과의 증거로 사용하지 않습니다.
      try {
        var response = active.get(20, TimeUnit.SECONDS);
        assertThat(response.statusCode()).isIn(200, 202, 503);
        if (rolledBack) assertThat(response.statusCode()).isNotEqualTo(200);
      } catch (java.util.concurrent.ExecutionException error) {
        assertThat(error.getCause()).isInstanceOf(IOException.class);
      }
      if (rolledBack) {
        assertThat(count("commands")).isEqualTo(1);
        assertThat(count("trades")).isZero();
        assertThat(count("outbox")).isEqualTo(1);
        assertThat(count("ledger_entries")).isEqualTo(originalLedgerRows);
        balance(BUYER, "TQUOTE", "1000", "0");
        balance(SELLER, "TBASE", "9", "1");
      } else {
        assertThat(count("commands")).isEqualTo(2);
        assertThat(count("trades")).isEqualTo(1);
        balance(BUYER, "TQUOTE", "900", "0");
        assertThat(
                sql.queryForObject(
                    "SELECT owner_uuid FROM exchange.engine_state WHERE id=1", String.class))
            .isNull();
      }
      assertLedgerAndReservations();
      Path second = Files.createDirectory(directory.resolve("recovered"));
      Process recovered = start(second, "normal");
      var beforeRetry =
          http.send(
              request(second, "/v1/commands/by-request-id/active", null, 5),
              HttpResponse.BodyHandlers.ofString());
      assertThat(beforeRetry.statusCode()).isEqualTo(rolledBack ? 404 : 200);
      var retry =
          http.send(
              request(second, "/v1/orders", order("active"), 15),
              HttpResponse.BodyHandlers.ofString());
      assertThat(retry.statusCode()).isEqualTo(200);
      var json = JsonMapper.builder().build();
      assertThat(json.readTree(retry.body()).path("status").asString()).isEqualTo("FILLED");
      if (!rolledBack)
        assertThat(json.readTree(retry.body())).isEqualTo(json.readTree(beforeRetry.body()));
      var replay =
          http.send(
              request(second, "/v1/orders", order("active"), 15),
              HttpResponse.BodyHandlers.ofString());
      assertThat(replay.statusCode()).isEqualTo(200);
      assertThat(json.readTree(replay.body())).isEqualTo(json.readTree(retry.body()));
      assertThat(count("commands")).isEqualTo(2);
      assertThat(count("trades")).isEqualTo(1);
      assertThat(count("outbox")).isEqualTo(2);
      balance(BUYER, "TQUOTE", "900", "0");
      balance(BUYER, "TBASE", "1", "0");
      balance(SELLER, "TQUOTE", "100", "0");
      balance(SELLER, "TBASE", "9", "0");
      assertLedgerAndReservations();
      recovered.destroy();
      assertThat(recovered.waitFor(35, TimeUnit.SECONDS)).isTrue();
    }
  }

  private Process start(Path signals, String mode) throws Exception {
    var builder =
        new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-cp",
            System.getProperty("titan.test.runtime-classpath"),
            GracefulShutdownProcess.class.getName(),
            signals.toString(),
            mode);
    builder.environment().put("DB_URL", System.getenv("TEST_DB_URL"));
    builder.environment().put("DB_USER", System.getenv("TEST_DB_USER"));
    builder.environment().put("DB_PASSWORD", System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    var child =
        builder
            .redirectErrorStream(true)
            .redirectOutput(signals.resolve("output.log").toFile())
            .start();
    children.add(child);
    waitFor(
        child,
        signals,
        () -> Files.exists(signals.resolve("port")) && Files.size(signals.resolve("port")) > 0);
    return child;
  }

  private HttpRequest request(Path signals, String path, String body, int timeoutSeconds)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + Files.readString(signals.resolve("port")) + path))
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .header("Authorization", "Bearer " + Files.readString(signals.resolve("token")));
    if (body == null) return builder.GET().build();
    return builder
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
  }

  private String order(String key) {
    return "{\"requestId\":\""
        + key
        + "\",\"market\":\"TBASE-TQUOTE\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"timeInForce\":\"GTC\",\"price\":\"100\",\"quantity\":\"1\"}";
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private void waitFor(Process child, Path signals, Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready() && child.isAlive() && System.nanoTime() < deadline) Thread.sleep(10);
    assertThat(condition.ready()).as(Files.readString(signals.resolve("output.log"))).isTrue();
  }
}
