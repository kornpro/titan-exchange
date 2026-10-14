package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

class ConcurrentTradingDatabaseTest extends TradingDatabaseSupport {
  private TradingEngine engine;

  @BeforeEach
  void startEngine() {
    engine = new TradingEngine(service, dataSource, 100, false);
    engine.start();
  }

  @AfterEach
  void stopEngine() {
    if (engine != null) engine.stop();
  }

  @Test
  void simultaneousOrdersCannotReserveMoreThanTheAvailableBalance() throws Exception {
    var requests = new ArrayList<TradingRequest>();
    for (int i = 0; i < 20; i++) requests.add(order(BUYER_ACTOR, "buy-" + i, Side.BUY, "100", "1"));
    var results = concurrently(requests);
    assertThat(results).filteredOn(result -> result.code().equals("ORDER_ACCEPTED")).hasSize(10);
    assertThat(results)
        .filteredOn(result -> result.code().equals("INSUFFICIENT_BALANCE"))
        .hasSize(10);
    assertThat(count("commands")).isEqualTo(20);
    assertThat(count("orders")).isEqualTo(10);
    assertThat(count("trades")).isZero();
    balance(BUYER, "TQUOTE", "0", "1000");
    assertConsistent();
  }

  @Test
  void simultaneousDuplicateOrdersAndCancelsChangeTheBalanceOnlyOnce() throws Exception {
    var request = order(BUYER_ACTOR, "one-buy", Side.BUY, "100", "1");
    var orders = concurrently(Collections.nCopies(16, request));
    for (var result : orders) assertThat(result).isEqualTo(orders.getFirst());
    assertThat(count("commands")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    var cancel = new CancelOrder(BUYER_ACTOR, "one-cancel", orders.getFirst().orderId());
    var cancellations = concurrently(Collections.nCopies(16, cancel));
    for (var result : cancellations) assertThat(result).isEqualTo(cancellations.getFirst());
    assertThat(cancellations.getFirst().code()).isEqualTo("ORDER_CANCELED");
    assertThat(count("commands")).isEqualTo(2);
    assertThat(count("orders")).isEqualTo(1);
    assertThat(count("outbox")).isEqualTo(2);
    balance(BUYER, "TQUOTE", "1000", "0");
    assertConsistent();
  }

  @Test
  void manyCustomersMatchByPriceThenAcceptedSequenceDespiteConcurrentReplays() throws Exception {
    var requests = new ArrayList<TradingRequest>();
    for (int i = 0; i < 12; i++) {
      UUID actor = uuid(100 + i);
      UUID account = uuid(200 + i);
      sql.update(
          "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES (?,'CUSTOMER','test',?)",
          actor,
          "seller-" + i);
      sql.update(
          "INSERT INTO exchange.accounts(id,principal_id,kind,status) VALUES"
              + " (?,?,'CUSTOMER','ACTIVE')",
          account,
          actor);
      sql.update(
          "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available)"
              + " VALUES (?,'CUSTOMER','TBASE',1),(?,'CUSTOMER','TQUOTE',0)",
          account,
          account);
      var request = order(actor, "sell", Side.SELL, i % 2 == 0 ? "90" : "100", "1");
      requests.add(request);
      requests.add(request); // 서로 다른 고객은 같은 요청 번호를 사용할 수 있습니다.
    }
    var responses = concurrently(requests);
    for (int i = 0; i < 12; i++)
      assertThat(responses.get(i * 2)).isEqualTo(responses.get(i * 2 + 1));
    assertThat(count("commands")).isEqualTo(12);
    assertThat(count("orders")).isEqualTo(12);
    var expectedSellers =
        sql.queryForList(
            "SELECT id::text FROM exchange.orders"
                + " ORDER BY limit_price,priority_sequence LIMIT 10",
            String.class);
    var buy =
        engine
            .submit(order(BUYER_ACTOR, "buy-all", Side.BUY, "100", "10"))
            .await(Duration.ofSeconds(10));
    assertThat(buy.status()).isEqualTo("FILLED");
    assertThat(
            sql.queryForList(
                "SELECT seller_order_id::text FROM exchange.trades ORDER BY match_index",
                String.class))
        .containsExactlyElementsOf(expectedSellers);
    assertThat(count("trades")).isEqualTo(10);
    assertThat(count("commands")).isEqualTo(13);
    assertThat(count("outbox")).isEqualTo(13);
    balance(BUYER, "TQUOTE", "60", "0");
    balance(BUYER, "TBASE", "10", "0");
    assertThat(
            sql.queryForObject(
                "SELECT sum(available) FROM exchange.balances WHERE"
                    + " account_id NOT IN (?,?) AND asset_code='TQUOTE'",
                BigDecimal.class,
                BUYER,
                SELLER))
        .isEqualByComparingTo("940");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.orders WHERE status='OPEN'", Integer.class))
        .isEqualTo(2);
    assertConsistent();
  }

  @Test
  void cancellationRacingWithMatchingHasOneConsistentOutcome() throws Exception {
    var buy =
        engine
            .submit(order(BUYER_ACTOR, "buy", Side.BUY, "100", "1"))
            .await(Duration.ofSeconds(10));
    var results =
        concurrently(
            List.of(
                new CancelOrder(BUYER_ACTOR, "cancel", buy.orderId()),
                order(SELLER_ACTOR, "sell", Side.SELL, "90", "1")));
    var cancel = results.get(0);
    var sell = results.get(1);
    long cancelSequence =
        sql.queryForObject(
            "SELECT command_sequence FROM exchange.commands WHERE id=?",
            Long.class,
            cancel.commandId());
    long sellSequence =
        sql.queryForObject(
            "SELECT command_sequence FROM exchange.commands WHERE id=?",
            Long.class,
            sell.commandId());
    if (cancel.code().equals("ORDER_CANCELED")) {
      assertThat(cancelSequence).isLessThan(sellSequence);
      assertThat(sell.status()).isEqualTo("OPEN");
      assertThat(count("trades")).isZero();
      balance(BUYER, "TQUOTE", "1000", "0");
      balance(BUYER, "TBASE", "0", "0");
      balance(SELLER, "TBASE", "9", "1");
      balance(SELLER, "TQUOTE", "0", "0");
    } else {
      assertThat(sellSequence).isLessThan(cancelSequence);
      assertThat(cancel.code()).isEqualTo("ORDER_ALREADY_CLOSED");
      assertThat(cancel.status()).isEqualTo("FILLED");
      assertThat(sell.status()).isEqualTo("FILLED");
      assertThat(count("trades")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "900", "0");
      balance(BUYER, "TBASE", "1", "0");
      balance(SELLER, "TBASE", "9", "0");
      balance(SELLER, "TQUOTE", "100", "0");
    }
    assertThat(count("commands")).isEqualTo(3);
    assertThat(count("orders")).isEqualTo(2);
    assertConsistent();
  }

  private List<OrderOutcome> concurrently(List<? extends TradingRequest> requests)
      throws Exception {
    // 동시에 출발시키되 실제 큐 접수 순서는 고정하지 않습니다.
    var barrier = new CyclicBarrier(requests.size());
    try (var threads = Executors.newFixedThreadPool(requests.size())) {
      var futures = new ArrayList<Future<OrderOutcome>>();
      for (var request : requests) {
        futures.add(
            threads.submit(
                () -> {
                  barrier.await(5, TimeUnit.SECONDS);
                  return engine.submit(request).await(Duration.ofSeconds(15));
                }));
      }
      var results = new ArrayList<OrderOutcome>();
      for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
      return results;
    }
  }

  private void assertConsistent() {
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.balances WHERE available<0 OR reserved<0",
                Integer.class))
        .isZero();
    assertThat(
            sql.queryForObject(
                "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
        .isEqualTo((long) count("commands"));
    assertLedgerAndReservations();
  }

  private PlaceOrder order(UUID actor, String key, Side side, String price, String quantity) {
    return new PlaceOrder(
        actor, key, MARKET, side, new BigDecimal(price), new BigDecimal(quantity));
  }
}
