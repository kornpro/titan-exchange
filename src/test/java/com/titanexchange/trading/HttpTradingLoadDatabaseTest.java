package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 HTTP·JWT 검증·엔진·DB를 통과하는 짧은 응답 대기형 부하입니다. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "titan.security.enabled=true", "titan.security.issuer=https://issuer.test",
      "titan.security.jwk-set-uri=https://issuer.test/jwks", "titan.security.audience=titan-test",
      "titan.trading.response-wait-millis=100", "titan.trading.queue-capacity=100"
    })
@Import(OrderApiDatabaseTest.JwtTestConfiguration.class)
@Tag("http-load")
class HttpTradingLoadDatabaseTest extends TradingDatabaseSupport {
  private static final int CLIENTS = 8;
  private static final int SECONDS = 10;
  private static final int MAX_CYCLES = 1000;
  private static final Path REPORT = Path.of("build/reports/http-trading/load.txt");
  @LocalServerPort int port;
  @Autowired TradingEngine engine;
  private HttpClient http;
  private final JsonMapper json = JsonMapper.builder().build();
  private String buyerToken;
  private String sellerToken;

  // 클라이언트마다 자기 결과를 기록하고 종료 후 합칩니다.
  private static class Result {
    int matched;
    int canceled;
    final Map<Integer, Integer> statuses = new TreeMap<>();
    final List<Long> httpNanos = new ArrayList<>();
    final List<Long> completionNanos = new ArrayList<>();
  }

  @BeforeEach
  void startHttp() throws Exception {
    Files.deleteIfExists(REPORT);
    sql.update("UPDATE exchange.principals SET issuer=?", OrderApiDatabaseTest.ISSUER);
    sql.update(
        "UPDATE exchange.balances SET available=1000000 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    sql.update(
        "UPDATE exchange.balances SET available=1000 WHERE account_id=? AND asset_code='TBASE'",
        SELLER);
    // 기존 인증 테스트의 서명 키와 발급 코드를 재사용합니다. 원격 인증 서버는 호출하지 않습니다.
    buyerToken = OrderApiDatabaseTest.token("buyer", "orders:write orders:read");
    sellerToken = OrderApiDatabaseTest.token("seller", "orders:write orders:read");
    http =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    engine.start();
  }

  @AfterEach
  void closeHttp() {
    engine.stop();
    if (http != null) http.close();
  }

  @Test
  @Timeout(90)
  void concurrentSignedHttpOrdersKeepBalancesAndReplaysCorrect() throws Exception {
    var setup = new Result();
    assertThat(
            send("POST", "/v1/orders", order("unauthorized", "BUY", "100", "1"), null, setup)
                .statusCode())
        .isEqualTo(401);
    String readOnly = OrderApiDatabaseTest.token("buyer", "orders:read");
    assertThat(
            send("POST", "/v1/orders", order("forbidden", "BUY", "100", "1"), readOnly, setup)
                .statusCode())
        .isEqualTo(403);
    assertThat(count("commands")).isZero();
    var maker =
        complete("/v1/orders", order("maker", "SELL", "100", "1000"), "maker", sellerToken, setup);
    assertThat(maker.path("status").asString()).isEqualTo("OPEN");
    var ready = new CountDownLatch(CLIENTS);
    var start = new CountDownLatch(1);
    var results = new ArrayList<Result>();
    long began;
    long elapsed;
    try (var recording = TradingAllocationRecording.start();
        var threads = Executors.newFixedThreadPool(CLIENTS)) {
      var futures = new ArrayList<Future<Result>>();
      for (int i = 0; i < CLIENTS; i++) {
        int client = i;
        futures.add(
            threads.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(10, TimeUnit.SECONDS)) throw new TimeoutException("시작 대기 초과");
                  return runClient(client);
                }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      began = System.nanoTime();
      start.countDown();
      for (var future : futures) results.add(future.get(40, TimeUnit.SECONDS));
      elapsed = System.nanoTime() - began;
    }
    var canceledMaker =
        complete(
            "/v1/orders/" + maker.path("orderId").asString() + "/cancel",
            "{\"requestId\":\"maker-cancel\"}",
            "maker-cancel",
            sellerToken,
            setup);
    assertThat(canceledMaker.path("code").asString()).isEqualTo("ORDER_CANCELED");
    int matched = results.stream().mapToInt(r -> r.matched).sum();
    int canceled = results.stream().mapToInt(r -> r.canceled).sum();
    assertFinalState(matched, canceled);
    writeReport(results, elapsed);
  }

  private Result runClient(int client) throws Exception {
    var result = new Result();
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS);
    for (int cycle = 0; cycle < MAX_CYCLES && System.nanoTime() < until; cycle++) {
      String key = "http-" + client + "-" + cycle;
      boolean cancel = cycle % 4 == 0;
      String body = order(key, "BUY", cancel ? "90" : "100", "0.01");
      var placed = complete("/v1/orders", body, key, buyerToken, result);
      assertThat(placed.path("code").asString()).isEqualTo("ORDER_ACCEPTED");
      assertThat(complete("/v1/orders", body, key, buyerToken, result)).isEqualTo(placed);
      if (cancel) {
        assertThat(placed.path("status").asString()).isEqualTo("OPEN");
        String cancelKey = key + "-cancel";
        String path = "/v1/orders/" + placed.path("orderId").asString() + "/cancel";
        String cancelBody = json.writeValueAsString(Map.of("requestId", cancelKey));
        var outcome = complete(path, cancelBody, cancelKey, buyerToken, result);
        assertThat(outcome.path("code").asString()).isEqualTo("ORDER_CANCELED");
        assertThat(complete(path, cancelBody, cancelKey, buyerToken, result)).isEqualTo(outcome);
        result.canceled++;
      } else {
        assertThat(placed.path("status").asString()).isEqualTo("FILLED");
        result.matched++;
      }
    }
    assertThat(result.canceled).isPositive();
    return result;
  }

  private String order(String request, String side, String price, String quantity) {
    return json.writeValueAsString(
        Map.of(
            "requestId",
            request,
            "market",
            "TBASE-TQUOTE",
            "side",
            side,
            "type",
            "LIMIT",
            "timeInForce",
            "GTC",
            "price",
            price,
            "quantity",
            quantity));
  }

  private HttpResponse<String> send(
      String method, String path, String body, String token, Result result) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5));
    if (token != null) request.header("Authorization", "Bearer " + token);
    if (body != null) request.header("Content-Type", "application/json");
    request.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    long began = System.nanoTime();
    var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    result.httpNanos.add(System.nanoTime() - began);
    result.statuses.merge(response.statusCode(), 1, Integer::sum);
    return response;
  }

  private JsonNode complete(String path, String body, String key, String token, Result result)
      throws Exception {
    long began = System.nanoTime();
    long until = began + TimeUnit.SECONDS.toNanos(15);
    boolean polling = false;
    while (System.nanoTime() < until) {
      var response =
          polling
              ? send("GET", "/v1/commands/by-request-id/" + key, null, token, result)
              : send("POST", path, body, token, result);
      var value = json.readTree(response.body());
      if (response.statusCode() == 200) {
        UUID.fromString(value.path("commandId").asString());
        UUID.fromString(value.path("rootUuid").asString());
        UUID.fromString(value.path("uuid").asString());
        result.completionNanos.add(System.nanoTime() - began);
        return value;
      }
      if (!polling && response.statusCode() == 202) {
        assertThat(value.path("code").asString()).isEqualTo("RESULT_PENDING");
        polling = true;
      } else if (!polling && response.statusCode() == 503) {
        assertThat(value.path("code").asString()).isEqualTo("QUEUE_FULL");
        // 접수 거절만 같은 요청으로 재시도합니다. 다른 503이나 전송 오류는 실패입니다.
      } else if (!(polling && response.statusCode() == 404)) {
        throw new AssertionError(
            "예상하지 못한 HTTP 응답: " + response.statusCode() + " " + response.body());
      }
      Thread.sleep(20);
    }
    throw new TimeoutException("HTTP 결과 확정 대기 초과: " + key);
  }

  private void assertFinalState(int matched, int canceled) {
    assertThat(matched).isPositive();
    assertThat(canceled).isPositive();
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    assertThat(count("orders")).isEqualTo(1 + matched + canceled);
    assertThat(count("trades")).isEqualTo(matched);
    int commands = 2 + matched + 2 * canceled;
    assertThat(count("commands")).isEqualTo(commands);
    assertThat(count("outbox")).isEqualTo(commands);
    assertThat(
            sql.queryForObject(
                "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
        .isEqualTo((long) commands);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.orders WHERE status NOT IN ('FILLED','CANCELED')",
                Integer.class))
        .isZero();
    var quantity = new BigDecimal("0.01").multiply(BigDecimal.valueOf(matched));
    balance(BUYER, "TQUOTE", BigDecimal.valueOf(1000000L - matched).toPlainString(), "0");
    balance(BUYER, "TBASE", quantity.toPlainString(), "0");
    balance(SELLER, "TQUOTE", Integer.toString(matched), "0");
    balance(SELLER, "TBASE", new BigDecimal("1000").subtract(quantity).toPlainString(), "0");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.balances WHERE available<0 OR reserved<>0",
                Integer.class))
        .isZero();
    assertLedgerAndReservations();
    // 초기 자금은 테스트 준비 값입니다. 원장 합계는 초기 잔고와의 차이로 대조합니다.
    assertThat(
            sql.queryForObject(
                """
                SELECT count(*) FROM exchange.balances b
                WHERE b.available - CASE
                  WHEN account_id=? AND asset_code='TQUOTE' THEN 1000000
                  WHEN account_id=? AND asset_code='TBASE' THEN 1000 ELSE 0 END
                  <> COALESCE((SELECT sum(amount) FROM exchange.ledger_entries e
                    WHERE e.account_id=b.account_id AND e.asset_code=b.asset_code AND bucket='AVAILABLE'),0)
                OR b.reserved <> COALESCE((SELECT sum(amount) FROM exchange.ledger_entries e
                    WHERE e.account_id=b.account_id AND e.asset_code=b.asset_code AND bucket='RESERVED'),0)
                """,
                Integer.class,
                BUYER,
                SELLER))
        .isZero();
  }

  private void writeReport(List<Result> results, long elapsed) throws Exception {
    var statuses = new TreeMap<Integer, Integer>();
    for (var result : results)
      result.statuses.forEach((code, count) -> statuses.merge(code, count, Integer::sum));
    int matched = results.stream().mapToInt(r -> r.matched).sum();
    int canceled = results.stream().mapToInt(r -> r.canceled).sum();
    var report = new StringBuilder();
    report
        .append("scope=loopback_http_signed_jwt_engine_database_closed_loop\n")
        .append(
            "clients=8\n"
                + "queue_capacity=100\n"
                + "response_wait_millis=100\n"
                + "generation_seconds=10\n"
                + "max_cycles_per_client=1000\n")
        .append("java_version=")
        .append(System.getProperty("java.version"))
        .append('\n')
        .append("postgres_version=")
        .append(sql.queryForObject("SHOW server_version", String.class))
        .append('\n')
        .append("os_arch=")
        .append(System.getProperty("os.arch"))
        .append('\n')
        .append("max_heap_bytes=")
        .append(Runtime.getRuntime().maxMemory())
        .append('\n')
        .append("matched_orders=")
        .append(matched)
        .append('\n')
        .append("canceled_orders=")
        .append(canceled)
        .append('\n');
    report.append(
        String.format(
            Locale.ROOT,
            "elapsed_with_drain_seconds=%.3f\nnew_commands_per_second=%.3f\n",
            elapsed / 1e9,
            (matched + 2.0 * canceled) / (elapsed / 1e9)));
    statuses.forEach(
        (code, count) ->
            report.append("http_status_").append(code).append('=').append(count).append('\n'));
    appendLatency(
        report, "http", results.stream().flatMap(r -> r.httpNanos.stream()).sorted().toList());
    appendLatency(
        report,
        "completion",
        results.stream().flatMap(r -> r.completionNanos.stream()).sorted().toList());
    for (int i = 0; i < results.size(); i++) {
      var result = results.get(i);
      report.append("client_").append(i).append("_matched=").append(result.matched).append('\n');
      report.append("client_").append(i).append("_canceled=").append(result.canceled).append('\n');
      appendLatency(
          report, "client_" + i + "_completion", result.completionNanos.stream().sorted().toList());
    }
    report.append("final_consistency=passed\n");
    Files.createDirectories(REPORT.getParent());
    Files.writeString(REPORT, report);
    System.out.println(report);
  }

  private void appendLatency(StringBuilder report, String name, List<Long> samples) {
    report.append(name).append("_count=").append(samples.size()).append('\n');
    double[] fractions = {0.50, 0.95, 0.99, 1.0};
    String[] labels = {"p50", "p95", "p99", "max"};
    for (int i = 0; i < fractions.length; i++) {
      double millis = samples.get((int) Math.ceil(samples.size() * fractions[i]) - 1) / 1e6;
      report.append(String.format(Locale.ROOT, "%s_%s_ms=%.3f\n", name, labels[i], millis));
    }
  }
}
