package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.titanexchange.logging.*;
import com.titanexchange.matching.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;

class TradingEngineDatabaseTest extends TradingDatabaseSupport {
  private final List<TradingEngine> engines = new ArrayList<>();

  @AfterEach
  void stopEngines() {
    for (TradingEngine engine : engines) engine.stop();
  }

  @org.springframework.beans.factory.annotation.Autowired TradingMetrics metrics;

  @Test
  void timingsSeparateQueuedWorkFromExecutionAndExcludeQueueRejections() throws Exception {
    TradingMetrics.Snapshot before = metrics.snapshot();
    TradingEngine engine = createEngine(service, 1, metrics);
    engines.add(engine);
    engine.start();
    OrderTicket first;
    OrderTicket second;
    try (Connection blocker = lockEngineRow()) {
      first = engine.submit(request(BUYER_ACTOR, "timed-one", Side.BUY, "100", "1"));
      waitUntil(this::workerWaitingForLock);
      second = engine.submit(request(BUYER_ACTOR, "timed-two", Side.BUY, "100", "1"));
      OrderTicket rejected =
          engine.submit(request(BUYER_ACTOR, "timed-full", Side.BUY, "100", "1"));
      assertThatThrownBy(() -> await(rejected)).hasRootCauseMessage("QUEUE_FULL");
      // DB를 잡고 있는 동안 두 번째 요청은 큐에서 기다려야 합니다.
      Thread.sleep(40);
      blocker.rollback();
    }
    await(first);
    await(second);
    engine.stop(); // 결과 future와 finally의 통계 기록 사이 경합도 끝납니다.
    TradingMetrics.Snapshot after = metrics.snapshot();
    assertThat(after.queueWait().count() - before.queueWait().count()).isEqualTo(2);
    assertThat(after.transaction().count() - before.transaction().count()).isEqualTo(2);
    assertThat(after.execution().count() - before.execution().count()).isEqualTo(2);
    assertThat(after.matching().count() - before.matching().count()).isEqualTo(2);
    assertThat(after.queueWait().totalMillis() - before.queueWait().totalMillis())
        .isGreaterThan(30);
    assertThat(after.transaction().totalMillis() - before.transaction().totalMillis())
        .isGreaterThan(30);
    assertLedgerAndReservations();
  }

  @Test
  void queueProcessesInOrderAndReplayDoesNotApplyTwice() throws Exception {
    TradingEngine engine = start(service, 10);
    OrderTicket seller = engine.submit(request(SELLER_ACTOR, "sell", Side.SELL, "90", "0.4"));
    OrderTicket buyer = engine.submit(request(BUYER_ACTOR, "buy", Side.BUY, "100", "1"));
    OrderTicket replay = engine.submit(request(BUYER_ACTOR, "buy", Side.BUY, "100.00", "1.00"));
    assertThat(await(seller).status()).isEqualTo("OPEN");
    OrderOutcome result = await(buyer);
    assertThat(result.status()).isEqualTo("PARTIALLY_FILLED");
    assertThat(await(replay)).isEqualTo(result);
    assertThat(count("commands")).isEqualTo(2);
    balance(BUYER, "TQUOTE", "904", "60");
    assertLedgerAndReservations();
  }

  @Test
  void commitsBeforeMemoryApplyAndNextOrderUsesUpdatedBook() throws Exception {
    OrderTransactionService observed = spy(service);
    doAnswer(
            call -> {
              CommittedOrder result = (CommittedOrder) call.callRealMethod();
              Map<UUID, IndexedOrderBook> books = call.getArgument(4);
              if (result.incoming() != null) {
                assertThat(books.get(MARKET).containsOrder(result.incoming().id())).isFalse();
                assertThat(
                        sql.queryForObject(
                            "SELECT count(*) FROM exchange.orders WHERE id=?",
                            Integer.class,
                            result.incoming().id()))
                    .isEqualTo(1);
              }
              return result;
            })
        .when(observed)
        .placeOnEngine(any(), any(), any(), any(), anyMap(), anyLong());
    TradingEngine engine = start(observed, 10);
    await(engine.submit(request(SELLER_ACTOR, "sell", Side.SELL, "90", "1")));
    assertThat(await(engine.submit(request(BUYER_ACTOR, "buy", Side.BUY, "100", "1"))).status())
        .isEqualTo("FILLED");
    assertLedgerAndReservations();
  }

  @Test
  void restartRecoversOrdersAndAdvancesOwnershipEpoch() throws Exception {
    TradingEngine first = start(service, 10);
    await(first.submit(request(SELLER_ACTOR, "sell", Side.SELL, "90", "0.4")));
    long before = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
    first.stop();
    TradingEngine second = start(service, 10);
    assertThat(sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class))
        .isGreaterThan(before);
    assertThat(await(second.submit(request(BUYER_ACTOR, "buy", Side.BUY, "100", "1"))).status())
        .isEqualTo("PARTIALLY_FILLED");
    balance(BUYER, "TQUOTE", "904", "60");
    assertLedgerAndReservations();
  }

  @Test
  void fullQueueRejectsImmediatelyAndAwaitTimeoutDoesNotCancel() throws Exception {
    TradingEngine engine = start(service, 1);
    OrderTicket first;
    OrderTicket second;
    try (Connection blocker = lockEngineRow()) {
      first = engine.submit(request(BUYER_ACTOR, "one", Side.BUY, "100", "1"));
      waitUntil(this::workerWaitingForLock);
      second = engine.submit(request(BUYER_ACTOR, "two", Side.BUY, "200", "1"));
      OrderTicket third = engine.submit(request(BUYER_ACTOR, "three", Side.BUY, "300", "1"));
      assertThat(third.isDone()).isTrue();
      assertThatThrownBy(() -> await(third)).hasRootCauseMessage("QUEUE_FULL");
      assertThatExceptionOfType(TimeoutException.class)
          .isThrownBy(() -> first.await(Duration.ofMillis(20)));
      blocker.rollback();
    }
    assertThat(await(first).code()).isEqualTo("ORDER_ACCEPTED");
    assertThat(await(second).code()).isEqualTo("ORDER_ACCEPTED");
    assertThat(count("commands")).isEqualTo(2);
    assertLedgerAndReservations();
  }

  @Test
  void shutdownRejectsWaitingWorkButLetsCurrentTransactionFinish() throws Exception {
    TradingEngine engine = start(service, 2);
    OrderTicket active;
    try (var stopper = Executors.newSingleThreadExecutor();
        Connection blocker = lockEngineRow()) {
      active = engine.submit(request(BUYER_ACTOR, "active", Side.BUY, "100", "1"));
      waitUntil(this::workerWaitingForLock);
      OrderTicket waiting = engine.submit(request(BUYER_ACTOR, "waiting", Side.BUY, "200", "1"));
      var stopped =
          stopper.submit(
              () -> {
                engine.stop();
              });
      waitUntil(waiting::isDone);
      assertThatThrownBy(() -> await(waiting)).hasRootCauseMessage("ENGINE_NOT_READY");
      blocker.rollback();
      assertThat(await(active).code()).isEqualTo("ORDER_ACCEPTED");
      stopped.get(10, TimeUnit.SECONDS);
    }
    assertThat(engine.state()).isEqualTo(TradingEngine.State.STOPPED);
    assertThat(count("commands")).isEqualTo(1);
  }

  @Test
  void onlyOneOwnerAndDirectWriterCannotBypassQueue() throws Exception {
    TradingEngine owner = start(service, 10);
    TradingEngine second = createEngine(service, 10, metrics);
    engines.add(second);
    assertThatIllegalStateException().isThrownBy(second::start);
    assertThatIllegalStateException()
        .isThrownBy(() -> place(BUYER_ACTOR, "bypass", Side.BUY, "100", "1"));
    assertThat(await(owner.submit(request(BUYER_ACTOR, "queued", Side.BUY, "100", "1"))).code())
        .isEqualTo("ORDER_ACCEPTED");
    assertThat(count("commands")).isEqualTo(1);
  }

  @Test
  void requestConflictDoesNotStopEngine() throws Exception {
    TradingEngine engine = start(service, 10);
    await(engine.submit(request(BUYER_ACTOR, "same", Side.BUY, "100", "1")));
    assertThatThrownBy(
            () -> await(engine.submit(request(BUYER_ACTOR, "same", Side.BUY, "101", "1"))))
        .hasRootCauseMessage("IDEMPOTENCY_KEY_CONFLICT");
    assertThat(await(engine.submit(request(BUYER_ACTOR, "next", Side.BUY, "100", "1"))).code())
        .isEqualTo("ORDER_ACCEPTED");
    assertThat(engine.isRunning()).isTrue();
  }

  @Test
  void rollbackStopsEngineAndRestartCanRetrySameRequest() throws Exception {
    TradingEngine engine = start(service, 10);
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_outbox() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_outbox BEFORE INSERT ON exchange.outbox FOR EACH ROW EXECUTE"
            + " FUNCTION exchange.test_fail_outbox()");
    assertThatThrownBy(
        () -> await(engine.submit(request(BUYER_ACTOR, "retry", Side.BUY, "100", "1"))));
    waitUntil(() -> engine.state() == TradingEngine.State.FAILED);
    engine.stop();
    assertThat(count("commands")).isZero();
    balance(BUYER, "TQUOTE", "1000", "0");
    sql.execute("DROP TRIGGER test_fail_outbox ON exchange.outbox");
    TradingEngine restarted = start(service, 10);
    assertThat(
            await(restarted.submit(request(BUYER_ACTOR, "retry", Side.BUY, "100", "1"))).status())
        .isEqualTo("OPEN");
  }

  @Test
  void failureAfterCommitRecoversDurableOrderWithoutDoubleReservation() throws Exception {
    OrderTransactionService broken = spy(service);
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new IllegalStateException("test lost commit acknowledgement");
            })
        .when(broken)
        .placeOnEngine(any(), any(), any(), any(), anyMap(), anyLong());
    TradingEngine engine = start(broken, 10);
    assertThatThrownBy(
        () -> await(engine.submit(request(BUYER_ACTOR, "same", Side.BUY, "100", "1"))));
    waitUntil(() -> engine.state() == TradingEngine.State.FAILED);
    engine.stop();
    assertThat(count("commands")).isEqualTo(1);
    TradingEngine recovered = start(service, 10);
    assertThat(await(recovered.submit(request(BUYER_ACTOR, "same", Side.BUY, "100", "1"))).status())
        .isEqualTo("OPEN");
    assertThat(count("commands")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    await(recovered.submit(request(SELLER_ACTOR, "sell", Side.SELL, "90", "1")));
    assertThat(count("trades")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void memoryApplyFailureStopsAndRestartRebuildsFromCommittedDatabase() throws Exception {
    OrderTransactionService broken = spy(service);
    doAnswer(
            call -> {
              CommittedOrder committed = (CommittedOrder) call.callRealMethod();
              MatchPlan p = committed.plan();
              var nonexistent =
                  new MatchPlan.OrderResult(
                      uuid(999),
                      BigDecimal.ONE,
                      BigDecimal.ZERO,
                      BigDecimal.ZERO,
                      OrderStatus.FILLED);
              var corrupt =
                  new MatchPlan(
                      p.marketId(),
                      p.ruleVersion(),
                      p.incomingOrder(),
                      List.of(nonexistent),
                      p.trades(),
                      p.selfTradePrevented());
              return new CommittedOrder(
                  committed.outcome(), committed.incoming(), corrupt, committed.sequence());
            })
        .when(broken)
        .placeOnEngine(any(), any(), any(), any(), anyMap(), anyLong());
    TradingEngine engine = start(broken, 10);
    assertThatThrownBy(
        () -> await(engine.submit(request(SELLER_ACTOR, "sell", Side.SELL, "90", "1"))));
    waitUntil(() -> engine.state() == TradingEngine.State.FAILED);
    engine.stop();
    TradingEngine recovered = start(service, 10);
    assertThat(await(recovered.submit(request(BUYER_ACTOR, "buy", Side.BUY, "100", "1"))).status())
        .isEqualTo("FILLED");
    assertLedgerAndReservations();
  }

  @Test
  void changedEpochFencesOldWorkerBeforeAnyWrite() throws Exception {
    TradingEngine engine = start(service, 10);
    sql.execute("UPDATE exchange.engine_state SET epoch=epoch+1");
    assertThatThrownBy(
            () -> await(engine.submit(request(BUYER_ACTOR, "one", Side.BUY, "100", "1"))))
        .hasRootCauseMessage("ENGINE_FENCE_CHANGED");
    waitUntil(() -> engine.state() == TradingEngine.State.FAILED);
    assertThat(count("commands")).isZero();
  }

  @Test
  void lostAdvisoryConnectionStopsAcceptingOrders() throws Exception {
    TradingEngine engine = start(service, 10);
    sql.queryForList(
        "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype='advisory' AND classid=71002"
            + " AND objid=1 AND objsubid=2 AND database=(SELECT oid FROM pg_database WHERE"
            + " datname=current_database())");
    waitUntil(() -> engine.state() == TradingEngine.State.FAILED);
    assertThatThrownBy(
            () -> await(engine.submit(request(BUYER_ACTOR, "one", Side.BUY, "100", "1"))))
        .hasRootCauseMessage("ENGINE_NOT_READY");
    assertThat(count("commands")).isZero();
  }

  @Test
  void recoveryRejectsInconsistentReservations() {
    place(BUYER_ACTOR, "before", Side.BUY, "100", "1");
    sql.execute(
        "UPDATE exchange.balances SET reserved=99 WHERE account_id='"
            + BUYER
            + "' AND asset_code='TQUOTE'");
    TradingEngine engine = createEngine(service, 10, metrics);
    engines.add(engine);
    assertThatIllegalStateException().isThrownBy(engine::start);
    assertThat(engine.state()).isEqualTo(TradingEngine.State.FAILED);
  }

  @Test
  void queuedWorkKeepsRootAndGetsItsOwnExecutionUuid() throws Exception {
    TradingEngine engine = start(service, 10);
    TraceContext root = TraceContext.root();
    OrderTicket ticket;
    try (MdcScope ignored = MdcScope.open(root)) {
      ticket = engine.submit(request(BUYER_ACTOR, "trace", Side.BUY, "100", "1"));
    }
    OrderOutcome result = await(ticket);
    assertThat(result.rootUuid().toString()).isEqualTo(root.uuid());
    assertThat(result.uuid().toString()).isEqualTo(ticket.uuid()).isNotEqualTo(root.uuid());
    assertThat(sql.queryForObject("SELECT parent_uuid::text FROM exchange.commands", String.class))
        .isEqualTo(root.uuid());
  }

  @Test
  void unexpectedDatabaseSequenceStopsCachedEngine() throws Exception {
    TradingEngine engine = start(service, 10);
    sql.execute("UPDATE exchange.engine_state SET last_command_sequence=1");
    assertThatThrownBy(
            () -> await(engine.submit(request(BUYER_ACTOR, "one", Side.BUY, "100", "1"))))
        .hasRootCauseMessage("ENGINE_SEQUENCE_MISMATCH");
    waitUntil(() -> engine.state() == TradingEngine.State.FAILED);
    assertThat(count("commands")).isZero();
  }

  String queueType() {
    return "array";
  }

  private TradingEngine createEngine(
      OrderTransactionService target, int capacity, TradingMetrics metrics) {
    int slots =
        "disruptor".equals(queueType()) ? Integer.highestOneBit(capacity - 1) << 1 : capacity;
    if (capacity == 1) slots = 1;
    return new TradingEngine(target, dataSource, slots, false, metrics, queueType());
  }

  private TradingEngine start(OrderTransactionService target, int capacity) {
    TradingEngine engine = createEngine(target, capacity, metrics);
    engines.add(engine);
    engine.start();
    return engine;
  }

  private PlaceOrder request(UUID actor, String key, Side side, String price, String quantity) {
    return new PlaceOrder(
        actor, key, MARKET, side, new BigDecimal(price), new BigDecimal(quantity));
  }

  private OrderOutcome await(OrderTicket ticket) throws Exception {
    return ticket.await(Duration.ofSeconds(10));
  }

  private Connection lockEngineRow() throws Exception {
    Connection c = dataSource.getConnection();
    c.setAutoCommit(false);
    try (var s = c.prepareStatement("SELECT id FROM exchange.engine_state WHERE id=1 FOR UPDATE")) {
      s.execute();
    }
    return c;
  }

  private boolean workerWaitingForLock() {
    return sql.queryForObject(
            "SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND"
                + " wait_event_type='Lock' AND query LIKE '%engine_state%FOR UPDATE%'",
            Integer.class)
        > 0;
  }

  private void waitUntil(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
    assertThat(condition.getAsBoolean()).isTrue();
  }
}
