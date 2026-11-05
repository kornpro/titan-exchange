package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.logging.TraceContext;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;

class EngineFailoverDatabaseTest extends TradingDatabaseSupport {
  private final List<EngineFailoverCoordinator> coordinators = new ArrayList<>();
  private final List<TradingEngine> engines = new ArrayList<>();

  @AfterEach
  void stopAll() {
    for (var coordinator : coordinators) coordinator.stop();
    for (var engine : engines) engine.stop();
  }

  private TradingEngine engine() {
    var engine = new TradingEngine(service, dataSource, 16, false);
    engines.add(engine);
    return engine;
  }

  private EngineFailoverCoordinator watch(TradingEngine engine) {
    var coordinator = new EngineFailoverCoordinator(engine, 100, true);
    coordinators.add(coordinator);
    coordinator.start();
    return coordinator;
  }

  private PlaceOrder buy(String key) {
    return new PlaceOrder(
        BUYER_ACTOR, key, MARKET, Side.BUY, new BigDecimal("100"), BigDecimal.ONE);
  }

  private void until(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
    assertThat(condition.getAsBoolean()).isTrue();
  }

  @Test
  void standbyTakesOverAndOldTokenCannotWrite() throws Exception {
    var first = engine();
    var firstWatch = watch(first);
    until(first::isRunning);
    var initial = first.submit(buy("same")).await(Duration.ofSeconds(10));
    var token =
        new EngineToken(UUID.fromString(first.ownership().owner()), first.ownership().epoch());
    var second = engine();
    watch(second);
    until(() -> second.state() == TradingEngine.State.STANDBY);
    assertThat(new TradingEngineHealthIndicator(second).health().getStatus().getCode())
        .isEqualTo("OUT_OF_SERVICE");
    firstWatch.stop();
    until(second::isRunning);
    assertThat(second.ownership().epoch()).isGreaterThan(token.epoch());
    assertThat(second.submit(buy("same")).await(Duration.ofSeconds(10))).isEqualTo(initial);
    assertThatThrownBy(() -> service.recover(token)).hasMessage("ENGINE_FENCE_CHANGED");
    assertThatThrownBy(
            () ->
                service.placeOnEngine(
                    buy("stale"), TraceContext.root(), Instant.now(), token, Map.of(), 1))
        .hasMessage("ENGINE_FENCE_CHANGED");
    assertThat(count("commands")).isEqualTo(1);
    second
        .submit(new CancelOrder(BUYER_ACTOR, "cancel", initial.orderId()))
        .await(Duration.ofSeconds(10));
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }

  @Test
  void lostSessionRecoversWithoutTwoOwnersAndStoppedWatchDoesNotRestart() throws Exception {
    var first = engine();
    var firstWatch = watch(first);
    var second = engine();
    var secondWatch = watch(second);
    until(() -> first.isRunning() ^ second.isRunning());
    long epoch = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
    sql.queryForList(
        "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype='advisory' AND classid=71002"
            + " AND objid=1 AND objsubid=2 AND database=(SELECT oid FROM pg_database WHERE"
            + " datname=current_database())");
    until(
        () ->
            sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class) > epoch
                && (first.isRunning() ^ second.isRunning()));
    // 엔진의 접수 상태는 짧게 겹칠 수 있지만 DB 쓰기는 세대 번호로 항상 차단됩니다.
    Thread.sleep(1200);
    assertThat(first.isRunning() ^ second.isRunning()).isTrue();
    firstWatch.stop();
    secondWatch.stop();
    Thread.sleep(200);
    assertThat(first.isRunning()).isFalse();
    assertThat(second.isRunning()).isFalse();
    assertThat(
            sql.queryForObject("SELECT owner_uuid::text FROM exchange.engine_state", String.class))
        .isNull();
  }

  @Test
  void inconsistentReservationsNeverBecomeReady() throws Exception {
    place(BUYER_ACTOR, "seed", Side.BUY, "100", "1");
    sql.update(
        "UPDATE exchange.balances SET reserved=99 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    var engine = engine();
    var watch = watch(engine);
    until(() -> watch.status().role() == EngineFailoverCoordinator.Role.BACKOFF);
    assertThat(engine.isRunning()).isFalse();
    assertThat(new TradingEngineHealthIndicator(engine).health().getStatus().getCode())
        .isEqualTo("OUT_OF_SERVICE");
    sql.update(
        "UPDATE exchange.balances SET reserved=100 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    until(engine::isRunning);
    assertThat(count("commands")).isEqualTo(1);
  }
}
