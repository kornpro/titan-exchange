package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

/** HTTP가 아닌 실제 엔진·DB의 지속 처리와 종료 후 정합성을 검증합니다. */
@Tag("soak-load")
class SoakTradingDatabaseTest extends TradingDatabaseSupport {
  private static final int CLIENTS = 4;
  private static final int SECONDS = Integer.getInteger("titan.soak.seconds", 120);
  private static final int MAX_CYCLES_PER_CLIENT = 10000;
  private TradingEngine engine;
  private final java.util.concurrent.atomic.AtomicLong completedCalls =
      new java.util.concurrent.atomic.AtomicLong();
  private final List<String> observations = Collections.synchronizedList(new ArrayList<>());
  private ScheduledExecutorService observer;
  private ScheduledFuture<?> sampling;
  private long observationStart;

  private void sample() {
    var memory = java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
    var collectors = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();
    long count =
        collectors.stream().anyMatch(gc -> gc.getCollectionCount() < 0)
            ? -1
            : collectors.stream().mapToLong(gc -> gc.getCollectionCount()).sum();
    long millis =
        collectors.stream().anyMatch(gc -> gc.getCollectionTime() < 0)
            ? -1
            : collectors.stream().mapToLong(gc -> gc.getCollectionTime()).sum();
    observations.add(
        String.format(
            Locale.ROOT,
            "%.3f,%d,%d,%d,%d,%d,%d,%s,%d,%d",
            (System.nanoTime() - observationStart) / 1e9,
            memory.getUsed(),
            memory.getCommitted(),
            memory.getMax(),
            count,
            millis,
            engine.queuedCommands(),
            engine.state(),
            completedCalls.get(),
            java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount()));
  }

  private void stopObserver() throws Exception {
    if (observer == null) return;
    sampling.cancel(false);
    observer.shutdown();
    if (!observer.awaitTermination(5, TimeUnit.SECONDS)) throw new TimeoutException("관측 종료 대기 초과");
    // 주기 작업이 실패하면 조용히 관측을 누락시키지 않습니다.
    if (!sampling.isCancelled()) sampling.get();
    sample();
    var directory = Path.of("build/reports/soak-trading");
    Files.createDirectories(directory);
    Files.writeString(
        directory.resolve("samples.csv"),
        "elapsed_seconds,heap_used_bytes,heap_committed_bytes,heap_max_bytes,gc_count,gc_time_ms,queued_commands,engine_state,completed_calls,platform_threads\n"
            + String.join("\n", observations)
            + "\n");
    observer = null;
  }

  // 각 클라이언트가 자기 결과만 기록하고 모든 작업이 끝난 뒤 합칩니다.
  private static class Result {
    int matched;
    int canceled;
    int queueFull;
    int attempts;
    final List<Long> requestNanos = new ArrayList<>();
  }

  @AfterEach
  void stopEngine() throws Exception {
    try {
      stopObserver();
    } finally {
      if (engine != null) engine.stop();
    }
  }

  @Test
  @Timeout(720)
  void sustainedTradingWithJvmAndQueueSamples() throws Exception {
    assertThat(SECONDS).isBetween(60, 600);
    runLoad(100);
  }

  private void runLoad(int capacity) throws Exception {
    Files.deleteIfExists(Path.of("build/reports/soak-trading/queue-" + capacity + ".txt"));
    Files.deleteIfExists(Path.of("build/reports/soak-trading/samples.csv"));
    // 자금 소진이 처리량 측정을 가리지 않도록 전용 DB의 초기 잔고를 준비합니다.
    sql.update(
        "UPDATE exchange.balances SET available=1000000 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    sql.update(
        "UPDATE exchange.balances SET available=1000 WHERE account_id=? AND asset_code='TBASE'",
        SELLER);
    engine = new TradingEngine(service, dataSource, capacity, false);
    engine.start();
    var setup = new Result();
    var maker =
        send(
            new PlaceOrder(
                SELLER_ACTOR,
                "maker",
                MARKET,
                Side.SELL,
                new BigDecimal("100"),
                new BigDecimal("1000")),
            setup);
    assertThat(maker.status()).isEqualTo("OPEN");
    observationStart = System.nanoTime();
    sample();
    observer = Executors.newSingleThreadScheduledExecutor();
    sampling = observer.scheduleWithFixedDelay(this::sample, 1, 1, TimeUnit.SECONDS);

    var start = new CountDownLatch(1);
    var ready = new CountDownLatch(CLIENTS);
    var results = new ArrayList<Result>();
    long started;
    long completed;
    try (var threads = Executors.newFixedThreadPool(CLIENTS)) {
      var futures = new ArrayList<Future<Result>>();
      for (int i = 0; i < CLIENTS; i++) {
        int client = i;
        futures.add(
            threads.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(10, TimeUnit.SECONDS))
                    throw new IllegalStateException("시작 대기 초과");
                  return runClient(client);
                }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      started = System.nanoTime();
      start.countDown();
      // 새 주문 생성 종료 후에도 시작한 취소·재요청은 끝까지 완료합니다.
      for (var future : futures) results.add(future.get(SECONDS + 40, TimeUnit.SECONDS));
      completed = System.nanoTime();
    }
    assertThat(send(new CancelOrder(SELLER_ACTOR, "maker-cancel", maker.orderId()), setup).code())
        .isEqualTo("ORDER_CANCELED");

    int matched = results.stream().mapToInt(result -> result.matched).sum();
    int canceled = results.stream().mapToInt(result -> result.canceled).sum();
    assertFinalState(matched, canceled);
    assertThat(engine.queuedCommands()).isZero();
    assertThat(completed - started).isGreaterThanOrEqualTo(TimeUnit.SECONDS.toNanos(SECONDS));
    stopObserver();
    assertThat(observations.size()).isGreaterThanOrEqualTo(SECONDS / 2);
    for (var row : observations) {
      var columns = row.split(",");
      assertThat(Integer.parseInt(columns[6])).isBetween(0, capacity);
      assertThat(columns[7]).isEqualTo("RUNNING");
    }
    writeReport(capacity, completed - started, results);
  }

  private Result runClient(int client) throws Exception {
    var result = new Result();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS);
    for (int cycle = 0; cycle < MAX_CYCLES_PER_CLIENT && System.nanoTime() < deadline; cycle++) {
      String key = "client-" + client + "-" + cycle;
      boolean cancel = cycle % 4 == 0;
      var request =
          new PlaceOrder(
              BUYER_ACTOR,
              key,
              MARKET,
              Side.BUY,
              new BigDecimal(cancel ? "90" : "100"),
              new BigDecimal("0.01"));
      var order = send(request, result);
      assertThat(send(request, result)).isEqualTo(order);
      if (cancel) {
        assertThat(order.status()).isEqualTo("OPEN");
        var cancellation = new CancelOrder(BUYER_ACTOR, key + "-cancel", order.orderId());
        var outcome = send(cancellation, result);
        assertThat(outcome.code()).isEqualTo("ORDER_CANCELED");
        assertThat(send(cancellation, result)).isEqualTo(outcome);
        result.canceled++;
      } else {
        assertThat(order.status()).isEqualTo("FILLED");
        result.matched++;
      }
      Thread.sleep(100); // 무제한 부하 대신 일정한 쉬는 시간을 둔 지속 실행입니다.
    }
    // 작은 큐는 클라이언트별 처리 기회를 보장하지 않습니다. 분포는 보고서로 확인합니다.
    assertThat(result.canceled).isPositive();
    return result;
  }

  private OrderOutcome send(TradingRequest request, Result result) throws Exception {
    long started = System.nanoTime();
    long deadline = started + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      result.attempts++;
      try {
        var outcome = engine.submit(request).await(Duration.ofSeconds(10));
        completedCalls.incrementAndGet();
        result.requestNanos.add(System.nanoTime() - started);
        return outcome;
      } catch (ExecutionException error) {
        if (!(error.getCause() instanceof TradingUnavailableException unavailable)
            || !unavailable.getMessage().equals("QUEUE_FULL")) throw error;
        result.queueFull++;
        // 같은 요청 객체를 재사용합니다. 새 번호로 바꾸거나 무한히 재시도하지 않습니다.
        Thread.sleep(5);
      }
    }
    throw new TimeoutException("큐 포화 재시도 제한 초과");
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

  private void writeReport(int capacity, long elapsed, List<Result> results) throws Exception {
    var samples =
        results.stream().flatMap(result -> result.requestNanos.stream()).sorted().toList();
    int matched = results.stream().mapToInt(result -> result.matched).sum();
    int canceled = results.stream().mapToInt(result -> result.canceled).sum();
    int queueFull = results.stream().mapToInt(result -> result.queueFull).sum();
    int attempts = results.stream().mapToInt(result -> result.attempts).sum();
    String report =
        String.format(
            Locale.ROOT,
            """
            scope=paced_engine_database_soak_no_http
            clients=%d
            queue_capacity=%d
            generation_seconds=%d
            max_cycles_per_client=%d
            elapsed_with_drain_seconds=%.3f
            matched_orders=%d
            canceled_orders=%d
            logical_requests_including_replays=%d
            submission_attempts=%d
            queue_full_rejections=%d
            new_commands_per_second=%.3f
            request_p50_ms=%.3f
            request_p95_ms=%.3f
            request_p99_ms=%.3f
            request_max_ms=%.3f
            final_consistency=passed
            """,
            CLIENTS,
            capacity,
            SECONDS,
            MAX_CYCLES_PER_CLIENT,
            elapsed / 1e9,
            matched,
            canceled,
            samples.size(),
            attempts,
            queueFull,
            (matched + 2.0 * canceled) / (elapsed / 1e9),
            percentile(samples, 0.50),
            percentile(samples, 0.95),
            percentile(samples, 0.99),
            samples.getLast() / 1e6);
    var path = Path.of("build/reports/soak-trading/queue-" + capacity + ".txt");
    Files.createDirectories(path.getParent());
    var clients = new StringBuilder();
    for (int i = 0; i < results.size(); i++) {
      var result = results.get(i);
      clients.append(
          String.format(
              Locale.ROOT,
              "client_%d_matched=%d\n"
                  + "client_%d_canceled=%d\n"
                  + "client_%d_queue_full=%d\n"
                  + "client_%d_max_ms=%.3f\n",
              i,
              result.matched,
              i,
              result.canceled,
              i,
              result.queueFull,
              i,
              Collections.max(result.requestNanos) / 1e6));
    }
    String environment =
        "java_version="
            + System.getProperty("java.version")
            + "\n"
            + "os_arch="
            + System.getProperty("os.arch")
            + "\n"
            + "available_processors="
            + Runtime.getRuntime().availableProcessors()
            + "\n"
            + "max_heap_bytes="
            + Runtime.getRuntime().maxMemory()
            + "\n"
            + "postgres_version="
            + sql.queryForObject("SHOW server_version", String.class)
            + "\n";
    Files.writeString(
        path,
        environment + "client_pause_ms=100\nobservation_interval_ms=1000\n" + report + clients);
    System.out.println(report);
  }

  private double percentile(List<Long> samples, double fraction) {
    return samples.get((int) Math.ceil(samples.size() * fraction) - 1) / 1e6;
  }
}
