package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@Tag("database")
class OrderTransactionDatabaseTest {
  private static final UUID BUYER_ACTOR = uuid(1);
  private static final UUID SELLER_ACTOR = uuid(2);
  private static final UUID BUYER = uuid(11);
  private static final UUID SELLER = uuid(12);
  private static final UUID FEE = uuid(13);
  private static final UUID MARKET = uuid(21);
  @Autowired OrderTransactionService service;
  @Autowired LedgerWriter ledger;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
  @Autowired DataSource dataSource;
  private JdbcTemplate sql;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test")) {
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    }
    registry.add("spring.datasource.url", () -> url);
    registry.add("spring.datasource.username", () -> System.getenv("TEST_DB_USER"));
    registry.add(
        "spring.datasource.password", () -> System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    registry.add("titan.trading.fee-account-id", FEE::toString);
  }

  @BeforeEach
  void prepare() {
    sql = new JdbcTemplate(dataSource);
    clean();
    // 기본 파티션은 이 전용 테스트 DB에서만 사용합니다. 운영은 월별 사전 생성입니다.
    for (String table :
        new String[] {
          "trades", "account_trades", "ledger_transactions", "ledger_entries", "transaction_events"
        }) {
      sql.execute(
          "CREATE TABLE IF NOT EXISTS exchange."
              + table
              + "_test_default PARTITION OF exchange."
              + table
              + " DEFAULT");
    }
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES (?,"
            + " 'CUSTOMER','test','buyer'), (?, 'CUSTOMER','test','seller')",
        BUYER_ACTOR,
        SELLER_ACTOR);
    sql.update(
        "INSERT INTO exchange.accounts(id,principal_id,kind,status) VALUES"
            + " (?,?,'CUSTOMER','ACTIVE'),(?,?,'CUSTOMER','ACTIVE'),(?,NULL,'FEE','ACTIVE')",
        BUYER,
        BUYER_ACTOR,
        SELLER,
        SELLER_ACTOR,
        FEE);
    sql.execute("INSERT INTO exchange.assets VALUES ('TBASE',2,TRUE),('TQUOTE',2,TRUE)");
    sql.execute(
        "BEGIN; INSERT INTO"
            + " exchange.markets(id,symbol,base_asset,quote_asset,status,current_rule_version)"
            + " VALUES ('"
            + MARKET
            + "','TBASE-TQUOTE','TBASE','TQUOTE','OPEN',1); INSERT INTO"
            + " exchange.market_rules(market_id,version,price_tick,quantity_step,min_order_amount,max_order_amount,max_order_quantity,fee_rate)"
            + " VALUES ('"
            + MARKET
            + "',1,1,0.01,0.01,100000000,1000000,0); COMMIT;");
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available) VALUES"
            + " (?,'CUSTOMER','TQUOTE',1000),(?,'CUSTOMER','TBASE',0),(?,'CUSTOMER','TBASE',10),(?,'CUSTOMER','TQUOTE',0)",
        BUYER,
        BUYER,
        SELLER,
        SELLER);
  }

  @AfterEach
  void clean() {
    if (sql == null) return;
    sql.execute("DROP TRIGGER IF EXISTS test_fail_outbox ON exchange.outbox");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_outbox()");
    sql.execute("TRUNCATE exchange.principals, exchange.assets, exchange.commands CASCADE");
    sql.execute("UPDATE exchange.engine_state SET last_command_sequence=0 WHERE id=1");
  }

  @Test
  void reservesAndSettlesPartialTradeThenReleasesPriceImprovement() {
    OrderOutcome seller = place(SELLER_ACTOR, "sell", Side.SELL, "90", "0.4");
    OrderOutcome buyer = place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThat(seller.status()).isEqualTo("OPEN");
    assertThat(buyer.status()).isEqualTo("PARTIALLY_FILLED");
    balance(BUYER, "TQUOTE", "904", "60");
    balance(BUYER, "TBASE", "0.4", "0");
    balance(SELLER, "TQUOTE", "36", "0");
    balance(SELLER, "TBASE", "9.6", "0");
    assertThat(count("trades")).isEqualTo(1);
    assertThat(count("account_trades")).isEqualTo(2);
    assertThat(count("outbox")).isEqualTo(2);
    assertThat(
            sql.queryForObject(
                "SELECT sum(available+reserved) FROM exchange.balances WHERE asset_code='TQUOTE'",
                BigDecimal.class))
        .isEqualByComparingTo("1000");
    assertLedgerAndReservations();
  }

  @Test
  void chargesBothFeesAndReleasesAllReservationAfterFullFill() {
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.001");
    place(SELLER_ACTOR, "sell", Side.SELL, "123", "0.13");
    OrderOutcome buyer = place(BUYER_ACTOR, "buy", Side.BUY, "130", "0.13");
    assertThat(buyer.status()).isEqualTo("FILLED");
    balance(BUYER, "TQUOTE", "984", "0");
    balance(SELLER, "TQUOTE", "15.98", "0");
    balance(FEE, "TQUOTE", "0.02", "0");
    assertLedgerAndReservations();
  }

  @Test
  void existingBuyReservationIsAdjustedWhenNewSellArrives() {
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    place(SELLER_ACTOR, "sell", Side.SELL, "90", "0.4");
    balance(BUYER, "TQUOTE", "900", "60");
    balance(SELLER, "TQUOTE", "40", "0");
    assertThat(sql.queryForObject("SELECT price FROM exchange.trades", BigDecimal.class))
        .isEqualByComparingTo("100");
    assertLedgerAndReservations();
  }

  @Test
  void replayReturnsOriginalOutcomeAndNeverMovesMoneyTwice() {
    OrderOutcome first = place(BUYER_ACTOR, "same", Side.BUY, "100", "1");
    OrderOutcome replay = place(BUYER_ACTOR, "same", Side.BUY, "100.00", "1.00");
    assertThat(replay).isEqualTo(first);
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("orders")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> place(BUYER_ACTOR, "same", Side.BUY, "101", "1"))
        .withMessage("IDEMPOTENCY_KEY_CONFLICT");
    assertThat(count("commands")).isEqualTo(1);
  }

  @Test
  void insufficientBalanceIsPersistedAndRemainsRejectedAfterTopUp() {
    OrderOutcome first = place(BUYER_ACTOR, "too-large", Side.BUY, "2000", "1");
    assertThat(first.code()).isEqualTo("INSUFFICIENT_BALANCE");
    sql.execute(
        "UPDATE exchange.balances SET available=3000 WHERE account_id='"
            + BUYER
            + "' AND asset_code='TQUOTE'");
    assertThat(place(BUYER_ACTOR, "too-large", Side.BUY, "2000", "1")).isEqualTo(first);
    assertThat(count("orders")).isZero();
    assertThat(count("ledger_entries")).isZero();
    assertThat(count("command_results")).isEqualTo(1);
  }

  @Test
  void selfTradeKeepsPriorFillAndReleasesNewRemainder() {
    sql.execute(
        "UPDATE exchange.balances SET available=1 WHERE account_id='"
            + BUYER
            + "' AND asset_code='TBASE'");
    place(SELLER_ACTOR, "other-sell", Side.SELL, "90", "0.4");
    place(BUYER_ACTOR, "own-sell", Side.SELL, "95", "0.5");
    OrderOutcome result = place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThat(result.status()).isEqualTo("CANCELED");
    assertThat(new BigDecimal(result.filledQuantity())).isEqualByComparingTo("0.4");
    assertThat(new BigDecimal(result.canceledQuantity())).isEqualByComparingTo("0.6");
    balance(BUYER, "TQUOTE", "964", "0");
    balance(BUYER, "TBASE", "0.9", "0.5");
    assertThat(count("trades")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void lateDatabaseFailureRollsBackEveryEarlierWrite() {
    place(SELLER_ACTOR, "sell", Side.SELL, "90", "0.4");
    int originalLedger = count("ledger_entries");
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_outbox() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test late failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_outbox BEFORE INSERT ON exchange.outbox FOR EACH ROW EXECUTE"
            + " FUNCTION exchange.test_fail_outbox()");
    assertThatRuntimeException()
        .isThrownBy(() -> place(BUYER_ACTOR, "retry", Side.BUY, "100", "1"));
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("orders")).isEqualTo(1);
    assertThat(count("trades")).isZero();
    assertThat(count("ledger_entries")).isEqualTo(originalLedger);
    assertThat(
            sql.queryForObject(
                "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
        .isEqualTo(1);
    balance(BUYER, "TQUOTE", "1000", "0");
    balance(SELLER, "TBASE", "9.6", "0.4");
    sql.execute("DROP TRIGGER test_fail_outbox ON exchange.outbox");
    assertThat(place(BUYER_ACTOR, "retry", Side.BUY, "100", "1").status())
        .isEqualTo("PARTIALLY_FILLED");
    assertLedgerAndReservations();
  }

  @Test
  void concurrentDuplicateRequestsCommitOnce() throws Exception {
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = new CountDownLatch(1);
      Callable<OrderOutcome> call =
          () -> {
            start.await();
            return place(BUYER_ACTOR, "same", Side.BUY, "100", "1");
          };
      var first = pool.submit(call);
      var second = pool.submit(call);
      start.countDown();
      assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(second.get(15, TimeUnit.SECONDS));
    }
    assertThat(count("commands")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    assertLedgerAndReservations();
  }

  @Test
  void concurrentOrdersCannotOverspendSharedBalance() throws Exception {
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = new CountDownLatch(1);
      var first =
          pool.submit(
              () -> {
                start.await();
                return place(BUYER_ACTOR, "one", Side.BUY, "600", "1");
              });
      var second =
          pool.submit(
              () -> {
                start.await();
                return place(BUYER_ACTOR, "two", Side.BUY, "600", "1");
              });
      start.countDown();
      assertThat(
              java.util.List.of(
                  first.get(15, TimeUnit.SECONDS).code(), second.get(15, TimeUnit.SECONDS).code()))
          .containsExactlyInAnyOrder("ORDER_ACCEPTED", "INSUFFICIENT_BALANCE");
    }
    balance(BUYER, "TQUOTE", "400", "600");
    assertLedgerAndReservations();
  }

  @Test
  void marketAccountAndTickRejectionsAreDurable() {
    assertThat(place(BUYER_ACTOR, "bad-tick", Side.BUY, "100.1", "1").code())
        .isEqualTo("INVALID_ORDER");
    sql.execute("UPDATE exchange.markets SET status='PAUSED'");
    assertThat(place(BUYER_ACTOR, "paused", Side.BUY, "100", "1").code())
        .isEqualTo("MARKET_PAUSED");
    sql.execute("UPDATE exchange.accounts SET status='TRADING_BLOCKED' WHERE id='" + BUYER + "'");
    assertThat(place(BUYER_ACTOR, "blocked", Side.BUY, "100", "1").code())
        .isEqualTo("ACCOUNT_TRADING_BLOCKED");
    assertThat(count("commands")).isEqualTo(3);
    assertThat(count("orders")).isZero();
  }

  @Test
  void multipleFillsReleaseUnusedFeeRoundingReservation() {
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.001");
    place(SELLER_ACTOR, "sell-one", Side.SELL, "999", "0.01");
    place(SELLER_ACTOR, "sell-two", Side.SELL, "999", "0.01");
    OrderOutcome result = place(BUYER_ACTOR, "buy", Side.BUY, "999", "0.02");
    assertThat(result.status()).isEqualTo("FILLED");
    balance(BUYER, "TQUOTE", "980.02", "0");
    balance(SELLER, "TQUOTE", "19.98", "0");
    assertThat(count("trades")).isEqualTo(2);
    assertLedgerAndReservations();
  }

  @Test
  void unbalancedLedgerIsRejectedBeforeAnyDatabaseWrite() {
    var now = java.time.Instant.now();
    var command =
        new TradingRows.Command(
            uuid(91),
            BUYER_ACTOR,
            "invalid-ledger",
            "0".repeat(64),
            1,
            uuid(92),
            uuid(93),
            null,
            now,
            now);
    var transaction =
        new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    assertThatIllegalStateException()
        .isThrownBy(
            () ->
                transaction.executeWithoutResult(
                    status ->
                        ledger.post(
                            command,
                            1,
                            "ORDER_RESERVE",
                            null,
                            null,
                            java.util.List.of(
                                new LedgerWriter.Entry(
                                    BUYER,
                                    "TQUOTE",
                                    LedgerWriter.Bucket.AVAILABLE,
                                    BigDecimal.ONE)))));
    assertThat(count("ledger_transactions")).isZero();
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  private OrderOutcome place(UUID actor, String key, Side side, String price, String quantity) {
    return service.place(
        new PlaceOrder(actor, key, MARKET, side, new BigDecimal(price), new BigDecimal(quantity)));
  }

  private void balance(UUID account, String asset, String available, String reserved) {
    assertThat(
            sql.queryForObject(
                "SELECT available FROM exchange.balances WHERE account_id=? AND asset_code=?",
                BigDecimal.class,
                account,
                asset))
        .isEqualByComparingTo(available);
    assertThat(
            sql.queryForObject(
                "SELECT reserved FROM exchange.balances WHERE account_id=? AND asset_code=?",
                BigDecimal.class,
                account,
                asset))
        .isEqualByComparingTo(reserved);
  }

  private void assertLedgerAndReservations() {
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM (SELECT ledger_transaction_id,asset_code FROM"
                    + " exchange.ledger_entries GROUP BY ledger_transaction_id,asset_code HAVING"
                    + " sum(amount)<>0) broken",
                Integer.class))
        .isZero();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.balances b WHERE b.reserved <> COALESCE((SELECT"
                    + " sum(o.reserved_amount) FROM exchange.orders o WHERE"
                    + " o.account_id=b.account_id AND o.reserved_asset=b.asset_code),0)",
                Integer.class))
        .isZero();
  }

  private int count(String table) {
    return sql.queryForObject("SELECT count(*) FROM exchange." + table, Integer.class);
  }

  private static UUID uuid(int value) {
    return new UUID(0, value);
  }
}
