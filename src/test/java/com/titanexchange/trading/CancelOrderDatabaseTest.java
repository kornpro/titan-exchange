package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.*;

class CancelOrderDatabaseTest extends TradingDatabaseSupport {
  TradingEngine engine;

  @BeforeEach
  void start() {
    engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  OrderOutcome order(UUID actor, String key, Side side, String quantity) throws Exception {
    return engine
        .submit(
            new PlaceOrder(
                actor, key, MARKET, side, new BigDecimal("100"), new BigDecimal(quantity)))
        .await(Duration.ofSeconds(5));
  }

  OrderOutcome cancel(UUID actor, String key, UUID id) throws Exception {
    return engine.submit(new CancelOrder(actor, key, id)).await(Duration.ofSeconds(5));
  }

  @Test
  void cancellationReleasesReservationAndRemovesBookEntry() throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    var result = cancel(BUYER_ACTOR, "cancel", placed.orderId());
    assertThat(result.code()).isEqualTo("ORDER_CANCELED");
    assertThat(result.canceledQuantity()).isEqualTo("1.000000000000000000");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(order(SELLER_ACTOR, "sell", Side.SELL, "1").status()).isEqualTo("OPEN");
    assertThat(count("trades")).isZero();
    assertLedgerAndReservations();
  }

  @Test
  void partialFillThenCancelPreservesFilledQuantityAndSurvivesRestart() throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    order(SELLER_ACTOR, "sell", Side.SELL, "0.4");
    var result = cancel(BUYER_ACTOR, "cancel", placed.orderId());
    assertThat(new BigDecimal(result.filledQuantity())).isEqualByComparingTo("0.4");
    assertThat(new BigDecimal(result.canceledQuantity())).isEqualByComparingTo("0.6");
    balance(BUYER, "TQUOTE", "960", "0");
    engine.stop();
    engine.start();
    assertThat(cancel(BUYER_ACTOR, "cancel", placed.orderId())).isEqualTo(result);
    assertThat(order(SELLER_ACTOR, "sell-after", Side.SELL, "0.6").status()).isEqualTo("OPEN");
    assertLedgerAndReservations();
  }

  @Test
  void replayAndAlreadyClosedDoNotReleaseTwice() throws Exception {
    var placed = order(SELLER_ACTOR, "sell", Side.SELL, "1");
    var first = cancel(SELLER_ACTOR, "cancel", placed.orderId());
    int ledgerCount = count("ledger_transactions");
    assertThat(cancel(SELLER_ACTOR, "cancel", placed.orderId())).isEqualTo(first);
    assertThat(cancel(SELLER_ACTOR, "cancel-again", placed.orderId()).code())
        .isEqualTo("ORDER_ALREADY_CLOSED");
    assertThat(count("ledger_transactions")).isEqualTo(ledgerCount);
    balance(SELLER, "TBASE", "10", "0");
    assertThatThrownBy(() -> cancel(SELLER_ACTOR, "sell", placed.orderId()))
        .hasRootCauseMessage("IDEMPOTENCY_KEY_CONFLICT");
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
  }

  @Test
  void filledOrderCancellationReturnsCurrentState() throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    order(SELLER_ACTOR, "sell", Side.SELL, "1");
    assertThat(cancel(BUYER_ACTOR, "cancel", placed.orderId()).status()).isEqualTo("FILLED");
    balance(BUYER, "TQUOTE", "900", "0");
    assertLedgerAndReservations();
  }

  @Test
  void pausedMarketAndTradingBlockedAccountCanCancel() throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    sql.update("UPDATE exchange.accounts SET status='TRADING_BLOCKED' WHERE id=?", BUYER);
    sql.update("UPDATE exchange.markets SET status='PAUSED' WHERE id=?", MARKET);
    assertThat(cancel(BUYER_ACTOR, "cancel", placed.orderId()).code()).isEqualTo("ORDER_CANCELED");
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  @Test
  void anotherCustomersOrderIsIndistinguishableFromMissingOrder() throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    assertThat(cancel(SELLER_ACTOR, "other", placed.orderId()).code()).isEqualTo("ORDER_NOT_FOUND");
    assertThat(cancel(SELLER_ACTOR, "missing", UUID.randomUUID()).code())
        .isEqualTo("ORDER_NOT_FOUND");
    balance(BUYER, "TQUOTE", "900", "100");
    assertLedgerAndReservations();
  }

  @Test
  void failedCancellationRollsBackReservationAndRecoversBook() throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_outbox() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test cancellation failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_outbox BEFORE INSERT ON exchange.outbox FOR EACH ROW EXECUTE"
            + " FUNCTION exchange.test_fail_outbox()");
    assertThatThrownBy(() -> cancel(BUYER_ACTOR, "cancel", placed.orderId()))
        .isInstanceOf(java.util.concurrent.ExecutionException.class);
    engine.stop();
    balance(BUYER, "TQUOTE", "900", "100");
    assertThat(count("commands")).isEqualTo(1);
    sql.execute("DROP TRIGGER test_fail_outbox ON exchange.outbox");
    engine.start();
    assertThat(cancel(BUYER_ACTOR, "cancel", placed.orderId()).code()).isEqualTo("ORDER_CANCELED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }

  @Test
  void committedCancellationWithLostAcknowledgmentDoesNotReleaseTwiceAfterRestart()
      throws Exception {
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    engine.stop();
    var uncertain = org.mockito.Mockito.spy(service);
    org.mockito.Mockito.doAnswer(
            invocation -> {
              invocation.callRealMethod();
              throw new IllegalStateException("simulated lost commit acknowledgment");
            })
        .when(uncertain)
        .cancelOnEngine(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyMap(),
            org.mockito.ArgumentMatchers.anyLong());
    engine = new TradingEngine(uncertain, dataSource, 10, false);
    engine.start();
    assertThatThrownBy(() -> cancel(BUYER_ACTOR, "cancel", placed.orderId()))
        .hasRootCauseMessage("simulated lost commit acknowledgment");
    engine.stop();
    balance(BUYER, "TQUOTE", "1000", "0");
    engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
    assertThat(cancel(BUYER_ACTOR, "cancel", placed.orderId()).code()).isEqualTo("ORDER_CANCELED");
    assertThat(count("commands")).isEqualTo(2);
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }

  @Test
  void cancellationReleasesReservedFeeAsWell() throws Exception {
    engine.stop();
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.01");
    engine.start();
    var placed = order(BUYER_ACTOR, "buy", Side.BUY, "1");
    balance(BUYER, "TQUOTE", "899", "101");
    cancel(BUYER_ACTOR, "cancel", placed.orderId());
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }
}
