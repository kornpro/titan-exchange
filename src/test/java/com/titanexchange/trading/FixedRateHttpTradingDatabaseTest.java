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

/** 응답과 독립된 일정으로 접수합니다. 발생기 누락과 서버 거절을 구분합니다. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "titan.security.enabled=true", "titan.security.issuer=https://issuer.test",
      "titan.security.jwk-set-uri=https://issuer.test/jwks", "titan.security.audience=titan-test",
      "titan.trading.response-wait-millis=100", "titan.trading.queue-capacity=2"
    })
@Import(OrderApiDatabaseTest.JwtTestConfiguration.class)
@Tag("fixed-rate-load")
class FixedRateHttpTradingDatabaseTest extends TradingDatabaseSupport {
  private static final int SECONDS = 5;
  private static final int MAX_IN_FLIGHT = 64;
  private static final long MAX_LAG = TimeUnit.MILLISECONDS.toNanos(50);
  private static final Path DIRECTORY = Path.of("build/reports/fixed-rate-http");
  @LocalServerPort int port;
  @Autowired TradingEngine engine;
  private HttpClient http;
  private final JsonMapper json = JsonMapper.builder().build();
  private String buyerToken;
  private String sellerToken;

  private record Attempt(String key, long launchLag, long roundTrip, int status, JsonNode body) {}

  @BeforeEach
  void start() throws Exception {
    sql.update("UPDATE exchange.principals SET issuer=?", OrderApiDatabaseTest.ISSUER);
    sql.update(
        "UPDATE exchange.balances SET available=1000000 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    sql.update(
        "UPDATE exchange.balances SET available=1000 WHERE account_id=? AND asset_code='TBASE'",
        SELLER);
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
  void stop() {
    engine.stop();
    if (http != null) http.close();
  }

  @Test
  @Timeout(120)
  void fiftyRequestsPerSecond() throws Exception {
    runRate(50);
  }

  @Test
  @Timeout(120)
  void threeHundredRequestsPerSecond() throws Exception {
    runRate(300);
  }

  private void runRate(int rate) throws Exception {
    Files.deleteIfExists(DIRECTORY.resolve("rate-" + rate + ".txt"));
    var maker =
        settle(
            send("POST", "/v1/orders", order("maker", "SELL", "1000"), sellerToken),
            "maker",
            sellerToken);
    assertThat(maker.path("status").asString()).isEqualTo("OPEN");
    var slots = new Semaphore(MAX_IN_FLIGHT);
    var attempts = new ArrayList<Attempt>();
    int skippedLate = 0;
    int skippedBusy = 0;
    long start = System.nanoTime();
    long ingressElapsed;
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<Future<Attempt>>();
      for (int i = 0; i < rate * SECONDS; i++) {
        long scheduled = start + TimeUnit.SECONDS.toNanos(i) / rate;
        long remaining = scheduled - System.nanoTime();
        if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining);
        // 크게 늦은 슬롯을 몰아서 보내지 않고 미전송으로 기록합니다.
        if (System.nanoTime() - scheduled > MAX_LAG) {
          skippedLate++;
          continue;
        }
        if (!slots.tryAcquire()) {
          skippedBusy++;
          continue;
        }
        String key = "rate-" + rate + "-" + i;
        futures.add(
            workers.submit(
                () -> {
                  try {
                    return submit(key, scheduled);
                  } finally {
                    slots.release();
                  }
                }));
      }
      ingressElapsed = System.nanoTime() - start;
      for (var future : futures) attempts.add(future.get(10, TimeUnit.SECONDS));
    }
    long responseElapsed = System.nanoTime() - start;
    assertThat(attempts.size() + skippedLate + skippedBusy).isEqualTo(rate * SECONDS);
    assertThat(attempts).isNotEmpty();
    var accepted = new HashSet<String>();
    int rejected = 0;
    int pending = 0;
    // 유입을 끝낸 다음 결과를 확인합니다. 조회 트래픽을 목표 POST 속도에 섞지 않습니다.
    for (var attempt : attempts) {
      if (attempt.status() == 503) {
        assertThat(attempt.body().path("code").asString()).isEqualTo("QUEUE_FULL");
        rejected++;
        continue;
      }
      assertThat(attempt.status()).isIn(200, 202);
      JsonNode outcome = attempt.body();
      if (attempt.status() == 202) {
        assertThat(outcome.path("code").asString()).isEqualTo("RESULT_PENDING");
        pending++;
        outcome = lookup(attempt.key(), buyerToken);
      }
      assertThat(outcome.path("code").asString()).isEqualTo("ORDER_ACCEPTED");
      assertThat(outcome.path("status").asString()).isEqualTo("FILLED");
      UUID.fromString(outcome.path("commandId").asString());
      UUID.fromString(outcome.path("rootUuid").asString());
      UUID.fromString(outcome.path("uuid").asString());
      assertThat(accepted.add(attempt.key())).isTrue();
    }
    var canceled =
        settle(
            send(
                "POST",
                "/v1/orders/" + maker.path("orderId").asString() + "/cancel",
                json.writeValueAsString(Map.of("requestId", "maker-cancel")),
                sellerToken),
            "maker-cancel",
            sellerToken);
    assertThat(canceled.path("code").asString()).isEqualTo("ORDER_CANCELED");
    assertThat(
            sql.queryForList(
                "SELECT request_id FROM exchange.commands WHERE actor_id=?",
                String.class,
                BUYER_ACTOR))
        .containsExactlyInAnyOrderElementsOf(accepted);
    assertThat(accepted.size() + rejected).isEqualTo(attempts.size());
    assertFinalState(accepted.size());
    writeReport(
        rate,
        attempts,
        skippedLate,
        skippedBusy,
        rejected,
        pending,
        ingressElapsed,
        responseElapsed);
  }

  private Attempt submit(String key, long scheduled) throws Exception {
    // JSON과 요청 객체 준비 시간도 실행 지연에 포함합니다.
    var request = request("POST", "/v1/orders", order(key, "BUY", "0.01"), buyerToken);
    long began = System.nanoTime();
    var response = http.send(request, HttpResponse.BodyHandlers.ofString());
    long completed = System.nanoTime();
    return new Attempt(
        key,
        began - scheduled,
        completed - began,
        response.statusCode(),
        json.readTree(response.body()));
  }

  private String order(String key, String side, String quantity) {
    return json.writeValueAsString(
        Map.of(
            "requestId",
            key,
            "market",
            "TBASE-TQUOTE",
            "side",
            side,
            "type",
            "LIMIT",
            "timeInForce",
            "GTC",
            "price",
            "100",
            "quantity",
            quantity));
  }

  private HttpRequest request(String method, String path, String body, String token) {
    var builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5))
            .header("Authorization", "Bearer " + token);
    if (body != null) builder.header("Content-Type", "application/json");
    return builder
        .method(
            method,
            body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body))
        .build();
  }

  private HttpResponse<String> send(String method, String path, String body, String token)
      throws Exception {
    return http.send(request(method, path, body, token), HttpResponse.BodyHandlers.ofString());
  }

  private JsonNode settle(HttpResponse<String> response, String key, String token)
      throws Exception {
    if (response.statusCode() == 202) {
      assertThat(json.readTree(response.body()).path("code").asString())
          .isEqualTo("RESULT_PENDING");
      return lookup(key, token);
    }
    assertThat(response.statusCode()).isEqualTo(200);
    return json.readTree(response.body());
  }

  private JsonNode lookup(String key, String token) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      var response = send("GET", "/v1/commands/by-request-id/" + key, null, token);
      if (response.statusCode() == 200) return json.readTree(response.body());
      assertThat(response.statusCode()).isEqualTo(404);
      Thread.sleep(20);
    }
    throw new TimeoutException("확정 결과 없음: " + key);
  }

  private void assertFinalState(int matched) {
    assertThat(matched).isPositive();
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    assertThat(count("orders")).isEqualTo(1 + matched);
    assertThat(count("trades")).isEqualTo(matched);
    int commands = 2 + matched;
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

  private void writeReport(
      int rate,
      List<Attempt> attempts,
      int late,
      int busy,
      int rejected,
      int pending,
      long ingressElapsed,
      long responseElapsed)
      throws Exception {
    var lines = new StringBuilder();
    lines
        .append("scope=fixed_schedule_loopback_http_no_ingress_retries\n")
        .append("target_requests_per_second=")
        .append(rate)
        .append('\n')
        .append("generation_seconds=")
        .append(SECONDS)
        .append('\n')
        .append("planned=")
        .append(rate * SECONDS)
        .append('\n')
        .append("sent=")
        .append(attempts.size())
        .append('\n')
        .append("generator_skipped_late=")
        .append(late)
        .append('\n')
        .append("generator_skipped_in_flight_limit=")
        .append(busy)
        .append('\n')
        .append("http_200=")
        .append(attempts.size() - rejected - pending)
        .append('\n')
        .append("http_202=")
        .append(pending)
        .append('\n')
        .append("http_503_queue_full=")
        .append(rejected)
        .append('\n')
        .append("matched_orders=")
        .append(attempts.size() - rejected)
        .append('\n')
        .append("queue_capacity=2\nmax_in_flight=64\nmax_scheduler_lag_ms=50\n")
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
        .append('\n');
    lines.append(
        String.format(
            Locale.ROOT,
            "ingress_seconds=%.3f\n"
                + "initial_responses_drained_seconds=%.3f\n"
                + "sent_per_target_second=%.3f\n",
            ingressElapsed / 1e9,
            responseElapsed / 1e9,
            attempts.size() / (double) SECONDS));
    latency(lines, "launch_lag", attempts.stream().map(Attempt::launchLag).sorted().toList());
    latency(lines, "http", attempts.stream().map(Attempt::roundTrip).sorted().toList());
    latency(
        lines,
        "scheduled_to_response",
        attempts.stream().map(a -> a.launchLag() + a.roundTrip()).sorted().toList());
    for (int status : new int[] {200, 202, 503})
      latency(
          lines,
          "http_" + status,
          attempts.stream()
              .filter(a -> a.status() == status)
              .map(Attempt::roundTrip)
              .sorted()
              .toList());
    lines.append("final_consistency=passed\n");
    Files.createDirectories(DIRECTORY);
    Files.writeString(DIRECTORY.resolve("rate-" + rate + ".txt"), lines);
    System.out.println(lines);
  }

  private void latency(StringBuilder lines, String label, List<Long> values) {
    lines.append(label).append("_samples=").append(values.size()).append('\n');
    if (values.isEmpty()) return;
    double[] fractions = {.5, .95, .99, 1};
    String[] names = {"p50", "p95", "p99", "max"};
    for (int i = 0; i < fractions.length; i++)
      lines.append(
          String.format(
              Locale.ROOT,
              "%s_%s_ms=%.3f\n",
              label,
              names[i],
              values.get((int) Math.ceil(values.size() * fractions[i]) - 1) / 1e6));
  }
}
