package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
    properties = "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050")
class DepositDatabaseTest extends TradingDatabaseSupport {
  static final UUID SYSTEM = uuid(90);
  static final UUID CLEARING = uuid(80);
  TradingEngine engine;

  @BeforeEach
  void start() {
    sql.execute("TRUNCATE simulated_wallet.deposits");
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'SYSTEM','test','deposit-observer')",
        SYSTEM);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    sql.update(
        "INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo)"
            + " VALUES (gen_random_uuid(),?,'TQUOTE','SIM','sim-buyer','memo')",
        BUYER);
    restart();
  }

  void restart() {
    if (engine != null) engine.stop();
    engine = new TradingEngine(service, dataSource, 100, false);
    engine.start();
  }

  @AfterEach
  void stop() {
    if (engine != null) engine.stop();
    sql.execute("TRUNCATE simulated_wallet.deposits");
    sql.execute("DROP TRIGGER IF EXISTS test_fail_deposit ON exchange.transfer_events");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_deposit()");
  }

  ObserveDeposit observation(String key, int confirmations) {
    return new ObserveDeposit(
        SYSTEM,
        key,
        "TQUOTE",
        "tx",
        0,
        "sim-buyer",
        "memo",
        new BigDecimal("20"),
        confirmations,
        true);
  }

  OrderOutcome run(TradingRequest request) throws Exception {
    return engine.submit(request).await(Duration.ofSeconds(5));
  }

  @Test
  void analyticsRecordsCreditAndDurationOnce() throws Exception {
    sql.execute("TRUNCATE exchange.analytics_outbox");
    sql.execute("UPDATE exchange.analytics_capture_settings SET enabled=true WHERE id=1");
    try {
      var observed = run(observation("analytics-observe", 3));
      run(new CreditDeposit(SYSTEM, "analytics-credit", observed.depositId()));
      run(new CreditDeposit(SYSTEM, "analytics-credit", observed.depositId()));
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.analytics_outbox WHERE"
                      + " category='DEPOSIT_CREDITED'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              sql.queryForObject(
                  "SELECT amount FROM exchange.analytics_outbox WHERE category='DEPOSIT_DURATION'"
                      + " AND unit='MS'",
                  BigDecimal.class))
          .isGreaterThanOrEqualTo(BigDecimal.ZERO);
    } finally {
      sql.execute("UPDATE exchange.analytics_capture_settings SET enabled=false WHERE id=1");
      sql.execute("TRUNCATE exchange.analytics_outbox");
    }
  }

  @Test
  void confirmationAndConcurrentReplaysCreditOnceAcrossRestart() throws Exception {
    var first = run(observation("observe-1", 1));
    assertThat(first.status()).isEqualTo("DETECTED");
    assertThat(run(new CreditDeposit(SYSTEM, "credit-early", first.depositId())).code())
        .isEqualTo("DEPOSIT_NOT_CONFIRMED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(run(observation("observe-1", 1))).isEqualTo(first);
    run(observation("observe-3", 3));
    var request = new CreditDeposit(SYSTEM, "credit", first.depositId());
    var tickets = new ArrayList<OrderTicket>();
    for (int i = 0; i < 12; i++) tickets.add(engine.submit(request));
    var credited = tickets.getFirst().await(Duration.ofSeconds(5));
    for (var ticket : tickets) assertThat(ticket.await(Duration.ofSeconds(5))).isEqualTo(credited);
    assertThat(credited.code()).isEqualTo("DEPOSIT_CREDITED");
    restart();
    assertThat(run(request)).isEqualTo(credited);
    assertThat(run(new CreditDeposit(SYSTEM, "another-credit", first.depositId())).code())
        .isEqualTo("DEPOSIT_ALREADY_CREDITED");
    balance(BUYER, "TQUOTE", "1020", "0");
    balance(CLEARING, "TQUOTE", "-20", "0");
    assertThat(count("ledger_transactions")).isEqualTo(1);
    assertThat(count("outbox")).isZero();
    assertLedgerAndReservations();
  }

  @Test
  void reducedConfirmationsAndUnknownMemoCannotCredit() throws Exception {
    var first = run(observation("high", 3));
    run(observation("lower", 1));
    assertThat(run(new CreditDeposit(SYSTEM, "early", first.depositId())).code())
        .isEqualTo("DEPOSIT_NOT_CONFIRMED");
    var held =
        run(
            new ObserveDeposit(
                SYSTEM,
                "wrong-memo",
                "TQUOTE",
                "other",
                0,
                "sim-buyer",
                "wrong",
                new BigDecimal("20"),
                10,
                true));
    assertThat(held.status()).isEqualTo("HELD");
    assertThat(run(new CreditDeposit(SYSTEM, "held", held.depositId())).code())
        .isEqualTo("DEPOSIT_HELD");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(count("ledger_entries")).isZero();
  }

  @Test
  void conflictingEventIsHeldWithoutReplacingOriginalAmount() throws Exception {
    var first = run(observation("first", 3));
    var conflict =
        run(
            new ObserveDeposit(
                SYSTEM,
                "conflict",
                "TQUOTE",
                "tx",
                0,
                "sim-buyer",
                "memo",
                new BigDecimal("21"),
                3,
                true));
    assertThat(conflict.status()).isEqualTo("HELD");
    assertThat(sql.queryForObject("SELECT amount FROM exchange.deposits", BigDecimal.class))
        .isEqualByComparingTo("20");
    assertThat(run(new CreditDeposit(SYSTEM, "credit", first.depositId())).code())
        .isEqualTo("DEPOSIT_HELD");
    assertThat(count("deposits")).isEqualTo(1);
    assertThat(count("ledger_entries")).isZero();
  }

  @Test
  void invalidationAfterCreditRequiresReviewWithoutAutomaticDebit() throws Exception {
    var first = run(observation("first", 3));
    run(new CreditDeposit(SYSTEM, "credit", first.depositId()));
    var invalid =
        run(
            new ObserveDeposit(
                SYSTEM,
                "invalid",
                "TQUOTE",
                "tx",
                0,
                "sim-buyer",
                "memo",
                new BigDecimal("20"),
                0,
                false));
    assertThat(invalid.status()).isEqualTo("REVIEW_REQUIRED");
    assertThat(run(new CreditDeposit(SYSTEM, "retry-credit", first.depositId())).code())
        .isEqualTo("DEPOSIT_HELD");
    balance(BUYER, "TQUOTE", "1020", "0");
    assertThat(count("ledger_transactions")).isEqualTo(1);
  }

  @Test
  void customerAndConflictingRequestKeyAreRejectedWithoutStoppingEngine() throws Exception {
    var first = observation("key", 1);
    run(first);
    assertThatThrownBy(() -> run(observation("key", 3)))
        .hasCauseInstanceOf(OrderRequestException.class);
    assertThatThrownBy(
            () ->
                run(
                    new ObserveDeposit(
                        BUYER_ACTOR,
                        "customer",
                        "TQUOTE",
                        "new",
                        0,
                        "sim-buyer",
                        "memo",
                        new BigDecimal("20"),
                        3,
                        true)))
        .hasCauseInstanceOf(OrderRequestException.class);
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    assertThat(count("commands")).isEqualTo(1);
  }

  @Test
  void frozenRuleAndDisabledAddressAreCheckedBeforeCredit() throws Exception {
    var first = run(observation("first", 2));
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',2,1,1,1,1000,1,CURRENT_TIMESTAMP)");
    assertThat(run(new CreditDeposit(SYSTEM, "still-early", first.depositId())).code())
        .isEqualTo("DEPOSIT_NOT_CONFIRMED");
    run(observation("confirmed", 3));
    sql.execute("UPDATE exchange.deposit_addresses SET enabled=false");
    assertThat(run(new CreditDeposit(SYSTEM, "disabled", first.depositId())).code())
        .isEqualTo("DEPOSIT_DISABLED");
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  @Test
  void suppliedTraceLinksObservationAndCreditButSeparatesExecutions() throws Exception {
    var root = com.titanexchange.logging.TraceContext.root();
    try (var ignored = com.titanexchange.logging.MdcScope.open(root)) {
      var observed = run(observation("observe", 3));
      var credited = run(new CreditDeposit(SYSTEM, "credit", observed.depositId()));
      assertThat(observed.rootUuid().toString()).isEqualTo(root.rootUuid());
      assertThat(credited.rootUuid()).isEqualTo(observed.rootUuid());
      assertThat(credited.uuid()).isNotEqualTo(observed.uuid());
    }
  }

  @Test
  void failedEventSaveRollsBackCreditAndSameRequestWorksAfterRecovery() throws Exception {
    var first = run(observation("first", 3));
    var request = new CreditDeposit(SYSTEM, "credit", first.depositId());
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_deposit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test deposit rollback'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_deposit BEFORE INSERT ON exchange.transfer_events FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_deposit()");
    assertThatThrownBy(() -> run(request))
        .isInstanceOf(java.util.concurrent.ExecutionException.class);
    engine.stop();
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("ledger_entries")).isZero();
    assertThat(sql.queryForObject("SELECT status FROM exchange.deposits", String.class))
        .isEqualTo("DETECTED");
    balance(BUYER, "TQUOTE", "1000", "0");
    sql.execute("DROP TRIGGER test_fail_deposit ON exchange.transfer_events");
    restart();
    assertThat(run(request).code()).isEqualTo("DEPOSIT_CREDITED");
    balance(BUYER, "TQUOTE", "1020", "0");
  }

  @org.springframework.beans.factory.annotation.Autowired
  com.titanexchange.deposit.SimulatedDepositMapper source;

  @org.springframework.beans.factory.annotation.Autowired
  com.titanexchange.api.DepositQueryService queries;

  @org.springframework.beans.factory.annotation.Autowired
  com.titanexchange.api.DepositQueryMapper queryMapper;

  UUID source(int confirmations) {
    return sql.queryForObject(
        "INSERT INTO"
            + " simulated_wallet.deposits(transaction_hash,event_index,asset,address,memo,amount,confirmations)"
            + " VALUES('source-tx',0,'TQUOTE','sim-buyer','memo',20,?) RETURNING id",
        UUID.class,
        confirmations);
  }

  com.titanexchange.deposit.SimulatedDepositWorker collector() {
    return new com.titanexchange.deposit.SimulatedDepositWorker(source, engine, SYSTEM);
  }

  @Test
  void collectorTracksRevisionsAndCreditsOnlyOnceAcrossRestart() throws Exception {
    UUID id = source(1);
    collector().runOnce();
    assertThat(sql.queryForObject("SELECT status FROM exchange.deposits", String.class))
        .isEqualTo("DETECTED");
    assertThat(collector().runOnce()).isFalse();
    balance(BUYER, "TQUOTE", "1000", "0");
    sql.update("UPDATE simulated_wallet.deposits SET confirmations=3 WHERE id=?", id);
    restart();
    collector().runOnce();
    balance(BUYER, "TQUOTE", "1020", "0");
    run(new CollectSimulatedDeposit(SYSTEM, "duplicate-collection", id));
    assertThat(count("ledger_transactions")).isEqualTo(1);
    assertThat(
            sql.queryForObject(
                "SELECT root_uuid=(SELECT root_uuid FROM simulated_wallet.deposits) FROM"
                    + " exchange.deposits",
                Boolean.class))
        .isTrue();
    sql.update("UPDATE simulated_wallet.deposits SET valid=false WHERE id=?", id);
    collector().runOnce();
    assertThat(sql.queryForObject("SELECT status FROM exchange.deposits", String.class))
        .isEqualTo("REVIEW_REQUIRED");
    balance(BUYER, "TQUOTE", "1020", "0");
    assertLedgerAndReservations();
  }

  @Test
  void collectionRollbackKeepsSourcePendingForRecovery() throws Exception {
    UUID id = source(3);
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_deposit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " IF NEW.to_status='CREDITED' THEN RAISE EXCEPTION 'test collection rollback'; END"
            + " IF; RETURN NEW; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_deposit BEFORE INSERT ON exchange.transfer_events FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_deposit()");
    assertThatThrownBy(() -> run(new CollectSimulatedDeposit(SYSTEM, "rollback", id)))
        .isInstanceOf(java.util.concurrent.ExecutionException.class)
        .hasStackTraceContaining("test collection rollback");
    engine.stop();
    assertThat(count("deposits")).isZero();
    assertThat(count("commands")).isZero();
    assertThat(
            sql.queryForObject(
                "SELECT processed_revision FROM simulated_wallet.deposits", Long.class))
        .isZero();
    balance(BUYER, "TQUOTE", "1000", "0");
    sql.execute("DROP TRIGGER test_fail_deposit ON exchange.transfer_events");
    restart();
    collector().runOnce();
    balance(BUYER, "TQUOTE", "1020", "0");
    assertLedgerAndReservations();
  }

  @Test
  void collectorRetriesDisabledCreditAndRejectsCustomerCollection() throws Exception {
    UUID id = source(1);
    collector().runOnce();
    assertThatThrownBy(() -> run(new CollectSimulatedDeposit(BUYER_ACTOR, "forbidden", id)))
        .hasCauseInstanceOf(OrderRequestException.class);
    sql.execute("UPDATE exchange.transfer_networks SET enabled=false WHERE code='SIM'");
    sql.update("UPDATE simulated_wallet.deposits SET confirmations=3 WHERE id=?", id);
    collector().runOnce();
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(
            sql.queryForObject(
                "SELECT processed_revision<revision FROM simulated_wallet.deposits", Boolean.class))
        .isTrue();
    sql.execute("UPDATE exchange.transfer_networks SET enabled=true WHERE code='SIM'");
    sql.execute(
        "UPDATE simulated_wallet.deposits SET next_check_at=clock_timestamp()-interval '1 second'");
    collector().runOnce();
    balance(BUYER, "TQUOTE", "1020", "0");
    assertLedgerAndReservations();
  }

  @Test
  void depositCursorPagesEqualTimesAndBindsOwnerAndConditions() throws Exception {
    for (int n = 0; n < 53; n++)
      run(
          new ObserveDeposit(
              SYSTEM,
              "page-" + n,
              "TQUOTE",
              "tx-" + n,
              0,
              "sim-buyer",
              "memo",
              new BigDecimal("20"),
              1,
              true));
    var from = java.time.Instant.parse("2026-01-01T00:00:00Z");
    var to = from.plusSeconds(60);
    sql.update("UPDATE exchange.deposits SET created_at=?", java.sql.Timestamp.from(from));
    var first = queries.page(BUYER_ACTOR, false, from, to, null, null);
    var second = queries.page(BUYER_ACTOR, false, from, to, null, first.nextCursor());
    assertThat(first.items()).hasSize(50);
    assertThat(second.items()).hasSize(3);
    assertThat(second.hasNext()).isFalse();
    var ids = new ArrayList<String>();
    first.items().forEach(d -> ids.add(d.id()));
    second.items().forEach(d -> ids.add(d.id()));
    assertThat(ids)
        .containsExactlyElementsOf(
            sql.queryForList(
                "SELECT id::text FROM exchange.deposits ORDER BY created_at"
                    + " DESC,exchange.deposits.id DESC",
                String.class));
    assertThat(queries.page(SELLER_ACTOR, false, from, to, null, null).items()).isEmpty();
    assertThat(
            queryMapper.detail(UUID.fromString(first.items().getFirst().id()), SELLER_ACTOR, false))
        .isNull();
    assertThatThrownBy(() -> queries.page(SELLER_ACTOR, false, from, to, null, first.nextCursor()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> queries.page(BUYER_ACTOR, false, from, to, "DETECTED", first.nextCursor()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(queries.page(SYSTEM, true, from, to, null, null).items()).hasSize(50);
  }
}
