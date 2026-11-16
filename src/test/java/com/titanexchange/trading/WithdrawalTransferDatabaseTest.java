package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.withdrawal.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
    properties = "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050")
class WithdrawalTransferDatabaseTest extends TradingDatabaseSupport {
  static final UUID SYSTEM = uuid(90),
      CLEARING = uuid(80),
      ADMIN_ACTOR = uuid(91),
      ADMIN = uuid(92);
  @Autowired WithdrawalTransferMapper transfers;
  @Autowired SimulatedWalletMapper wallets;
  TradingEngine engine;
  SimulatedWallet wallet;

  @BeforeEach
  void start() {
    sql.execute("TRUNCATE simulated_wallet.transfers");
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'SYSTEM','test','wallet'),(?,'ADMIN','test','operator')",
        SYSTEM,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'operator')",
        ADMIN,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    wallet = new SimulatedWallet(wallets, transactionManager);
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
    sql.execute("DROP TRIGGER IF EXISTS test_fail_transfer ON exchange.transfer_events");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_transfer()");
    sql.execute("TRUNCATE simulated_wallet.transfers");
  }

  OrderOutcome run(TradingRequest request) throws Exception {
    return engine.submit(request).await(Duration.ofSeconds(5));
  }

  UUID approved() throws Exception {
    var id =
        run(new RequestWithdrawal(
                BUYER_ACTOR,
                UUID.randomUUID().toString(),
                "TQUOTE",
                "sim-recipient",
                "",
                new BigDecimal("10")))
            .withdrawalId();
    run(
        new AdminWithdrawalDecision(
            ADMIN_ACTOR,
            UUID.randomUUID().toString(),
            id,
            ADMIN,
            AdminWithdrawalDecision.Action.APPROVE,
            "확인",
            "127.0.0.1"));
    return id;
  }

  WithdrawalWorker worker(WalletGateway gateway) {
    return new WithdrawalWorker(engine, transfers, gateway, SYSTEM);
  }

  void ready(UUID id) {
    sql.update(
        "UPDATE exchange.withdrawals SET next_check_at=clock_timestamp()-interval '1 second' WHERE"
            + " id=?",
        id);
  }

  void expire(UUID id) {
    sql.update(
        "UPDATE exchange.withdrawals SET lease_until=clock_timestamp()-interval '1"
            + " second',next_check_at=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
  }

  void confirmed() {
    sql.execute(
        "UPDATE simulated_wallet.transfers SET accepted_at=clock_timestamp()-interval '10"
            + " seconds'");
  }

  ClaimWithdrawal claim(UUID id) {
    UUID attempt = UUID.randomUUID();
    return new ClaimWithdrawal(SYSTEM, "claim-" + attempt, id, attempt);
  }

  ReportWithdrawal report(UUID id, UUID attempt, WalletGateway.Result result) {
    return new ReportWithdrawal(SYSTEM, "report-" + attempt, id, attempt, result);
  }

  void settled(UUID id) {
    assertThat(transfers.find(id).status()).isEqualTo("CONFIRMED");
    balance(BUYER, "TQUOTE", "989", "0");
    balance(CLEARING, "TQUOTE", "10", "0");
    balance(FEE, "TQUOTE", "1", "0");
    assertLedgerAndReservations();
    assertThat(sql.queryForObject("SELECT count(*) FROM simulated_wallet.transfers", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void analyticsRecordsConfirmationAndDurationOnce() throws Exception {
    sql.execute("TRUNCATE exchange.analytics_outbox");
    sql.execute("UPDATE exchange.analytics_capture_settings SET enabled=true WHERE id=1");
    try {
      UUID id = approved();
      worker(wallet).runOnce();
      confirmed();
      ready(id);
      worker(wallet).runOnce();
      worker(wallet).runOnce();
      settled(id);
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.analytics_outbox WHERE"
                      + " category='WITHDRAWAL_CONFIRMED'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              sql.queryForObject(
                  "SELECT amount FROM exchange.analytics_outbox WHERE"
                      + " category='WITHDRAWAL_DURATION' AND unit='MS'",
                  BigDecimal.class))
          .isGreaterThanOrEqualTo(BigDecimal.ZERO);
    } finally {
      sql.execute("UPDATE exchange.analytics_capture_settings SET enabled=false WHERE id=1");
      sql.execute("TRUNCATE exchange.analytics_outbox");
    }
  }

  @Test
  void acceptedThenLookupSettlesOnceAcrossRestart() throws Exception {
    UUID id = approved();
    assertThat(worker(wallet).runOnce()).isTrue();
    assertThat(transfers.find(id).status()).isIn("BROADCAST", "CONFIRMED");
    confirmed();
    ready(id);
    restart();
    worker(new SimulatedWallet(wallets, transactionManager)).runOnce();
    settled(id);
    assertThat(worker(wallet).runOnce()).isFalse();
    assertThat(count("ledger_transactions")).isEqualTo(2);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.withdrawal_attempts WHERE root_uuid=(SELECT"
                    + " root_uuid FROM exchange.withdrawals LIMIT 1)",
                Integer.class))
        .isGreaterThanOrEqualTo(1);
  }

  @Test
  void acceptedButLostResponseUsesLookupWithoutSendingAgain() throws Exception {
    UUID id = approved();
    AtomicInteger sends = new AtomicInteger();
    WalletGateway losing =
        new WalletGateway() {
          public Result send(WithdrawalTransferMapper.Row row) {
            sends.incrementAndGet();
            wallet.send(row);
            throw new IllegalStateException("lost response");
          }

          public Result lookup(WithdrawalTransferMapper.Row row) {
            return wallet.lookup(row);
          }
        };
    worker(losing).runOnce();
    assertThat(transfers.find(id).status()).isEqualTo("UNKNOWN");
    balance(BUYER, "TQUOTE", "989", "11");
    confirmed();
    ready(id);
    restart();
    worker(losing).runOnce();
    settled(id);
    assertThat(sends).hasValue(1);
  }

  @Test
  void crashBeforeSendLooksUpThenResendsSameTransferKey() throws Exception {
    UUID id = approved();
    UUID key = transfers.find(id).transferKey();
    var abandoned = claim(id);
    run(abandoned);
    expire(id);
    restart();
    worker(wallet).runOnce();
    assertThat(transfers.find(id).status()).isEqualTo("APPROVED");
    assertThat(
            sql.queryForObject(
                "SELECT outcome FROM exchange.withdrawal_attempts WHERE id=?",
                String.class,
                abandoned.attemptId()))
        .isEqualTo("UNKNOWN");
    ready(id);
    worker(wallet).runOnce();
    confirmed();
    ready(id);
    worker(wallet).runOnce();
    settled(id);
    assertThat(transfers.find(id).transferKey()).isEqualTo(key);
  }

  @Test
  void competingClaimsAndLateResultCannotOverwriteCurrentAttempt() throws Exception {
    UUID id = approved();
    var first = claim(id);
    var competing = claim(id);
    var a = engine.submit(first);
    var b = engine.submit(competing);
    assertThat(a.await(Duration.ofSeconds(5)).code()).isEqualTo("WITHDRAWAL_CLAIMED");
    assertThat(b.await(Duration.ofSeconds(5)).code()).isEqualTo("WITHDRAWAL_NOT_READY");
    wallet.send(transfers.find(id));
    confirmed();
    expire(id);
    var current = claim(id);
    run(current);
    var result = wallet.lookup(transfers.find(id));
    assertThat(run(report(id, first.attemptId(), result)).code())
        .isEqualTo("WITHDRAWAL_STALE_ATTEMPT");
    balance(BUYER, "TQUOTE", "989", "11");
    var finish = report(id, current.attemptId(), result);
    var outcome = run(finish);
    assertThat(run(finish)).isEqualTo(outcome);
    settled(id);
  }

  @Test
  void definiteRejectionRefundsButUnknownKeepsReservation() throws Exception {
    UUID id = approved();
    var first = claim(id);
    run(first);
    run(report(id, first.attemptId(), WalletGateway.Result.unknown()));
    balance(BUYER, "TQUOTE", "989", "11");
    ready(id);
    var second = claim(id);
    run(second);
    var finish =
        report(
            id, second.attemptId(), new WalletGateway.Result(WalletGateway.Outcome.REJECTED, null));
    run(finish);
    run(finish);
    assertThat(transfers.find(id).status()).isEqualTo("FAILED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }

  @Test
  void differentProviderIdAndUnauthorizedActorCannotSettle() throws Exception {
    UUID id = approved();
    var first = claim(id);
    assertThatThrownBy(() -> run(new ClaimWithdrawal(BUYER_ACTOR, "bad", id, UUID.randomUUID())))
        .hasCauseInstanceOf(OrderRequestException.class);
    run(first);
    run(
        report(
            id,
            first.attemptId(),
            new WalletGateway.Result(WalletGateway.Outcome.ACCEPTED, "sim-known")));
    ready(id);
    var second = claim(id);
    run(second);
    run(
        report(
            id,
            second.attemptId(),
            new WalletGateway.Result(WalletGateway.Outcome.CONFIRMED, "sim-different")));
    assertThat(transfers.find(id).status()).isEqualTo("UNKNOWN");
    assertThat(transfers.find(id).providerId()).isEqualTo("sim-known");
    balance(BUYER, "TQUOTE", "989", "11");
  }

  @Test
  void settlementFailureRollsBackAndLookupRecoversAfterRestart() throws Exception {
    UUID id = approved();
    var first = claim(id);
    run(first);
    wallet.send(transfers.find(id));
    confirmed();
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_transfer() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test rollback'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_transfer BEFORE INSERT ON exchange.transfer_events FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_transfer()");
    assertThatThrownBy(() -> run(report(id, first.attemptId(), wallet.lookup(transfers.find(id)))))
        .isInstanceOf(java.util.concurrent.ExecutionException.class);
    engine.stop();
    balance(BUYER, "TQUOTE", "989", "11");
    assertThat(count("ledger_transactions")).isEqualTo(1);
    sql.execute("DROP TRIGGER test_fail_transfer ON exchange.transfer_events");
    expire(id);
    restart();
    worker(wallet).runOnce();
    settled(id);
  }

  @Test
  void providerDeduplicatesConcurrentSendsAndRejectsChangedPayload() throws Exception {
    UUID id = approved();
    var row = transfers.find(id);
    var first = java.util.concurrent.CompletableFuture.supplyAsync(() -> wallet.send(row));
    var second =
        java.util.concurrent.CompletableFuture.supplyAsync(
            () -> new SimulatedWallet(wallets, transactionManager).send(row));
    assertThat(first.get().transactionId()).isEqualTo(second.get().transactionId());
    var changed =
        new WithdrawalTransferMapper.Row(
            row.id(),
            row.accountId(),
            row.asset(),
            "sim-other",
            row.memo(),
            row.amount(),
            row.fee(),
            row.status(),
            row.transferKey(),
            row.providerId(),
            row.attemptCount(),
            row.leaseOwner(),
            row.rootUuid(),
            row.parentUuid());
    assertThat(wallet.send(changed).outcome()).isEqualTo(WalletGateway.Outcome.UNKNOWN);
    assertThat(sql.queryForObject("SELECT count(*) FROM simulated_wallet.transfers", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void disabledNetworkStopsNewSendButAllowsExistingTransferLookup() throws Exception {
    UUID id = approved();
    sql.execute("UPDATE exchange.transfer_networks SET enabled=false WHERE code='SIM'");
    assertThat(worker(wallet).runOnce()).isFalse();
    assertThat(run(claim(id)).code()).isEqualTo("WITHDRAWAL_NOT_READY");
    sql.execute("UPDATE exchange.transfer_networks SET enabled=true WHERE code='SIM'");
    worker(wallet).runOnce();
    confirmed();
    ready(id);
    sql.execute("UPDATE exchange.transfer_networks SET enabled=false WHERE code='SIM'");
    worker(wallet).runOnce();
    settled(id);
  }

  @Autowired com.titanexchange.withdrawal.WithdrawalMonitorMapper monitor;
  @Autowired com.titanexchange.alert.OperationalAlertMapper alerts;

  @Test
  void monitorDetectsStallEvenWithRecentUpdatesAndDeduplicatesAlertKinds() throws Exception {
    sql.execute("TRUNCATE exchange.operational_alerts");
    try {
      UUID id = approved();
      assertThat(monitor.issues(300)).isEmpty();
      var first = claim(id);
      run(first);
      sql.update(
          "UPDATE exchange.withdrawal_attempts SET started_at=clock_timestamp()-interval '20"
              + " minutes' WHERE withdrawal_id=?",
          id);
      sql.update(
          "UPDATE exchange.withdrawals SET lease_until=clock_timestamp()-interval '6"
              + " minutes',updated_at=clock_timestamp() WHERE id=?",
          id);
      assertThat(monitor.issues(300))
          .extracting(a -> a.kind())
          .containsExactlyInAnyOrder("WITHDRAWAL_STALLED", "WITHDRAWAL_LEASE_EXPIRED");
      assertThat(alerts.detect(300)).isEqualTo(2);
      assertThat(alerts.detect(300)).isZero();
      sql.update(
          "UPDATE exchange.withdrawals SET lease_until=clock_timestamp()-interval '1 second' WHERE"
              + " id=?",
          id);
      assertThat(monitor.issues(300))
          .extracting(a -> a.kind())
          .containsExactly("WITHDRAWAL_STALLED");
      sql.update(
          "UPDATE exchange.withdrawal_attempts SET started_at=clock_timestamp() WHERE"
              + " withdrawal_id=?",
          id);
      assertThat(monitor.issues(300)).isEmpty();
      sql.update(
          "UPDATE exchange.withdrawal_attempts SET started_at=clock_timestamp()-interval '20"
              + " minutes' WHERE withdrawal_id=?",
          id);
      assertThat(alerts.detect(300)).isZero(); // 같은 출금·같은 사유로 경보를 추가하지 않습니다.
      balance(BUYER, "TQUOTE", "989", "11");
      assertLedgerAndReservations();
    } finally {
      sql.execute("TRUNCATE exchange.operational_alerts");
    }
  }

  @Test
  void monitorRequiresThreeConsecutiveCompletedUnknownAttemptsAndExcludesTerminal()
      throws Exception {
    sql.execute("TRUNCATE exchange.operational_alerts");
    try {
      UUID id = approved();
      for (int n = 0; n < 2; n++) {
        ready(id);
        var attempt = claim(id);
        run(attempt);
        run(report(id, attempt.attemptId(), WalletGateway.Result.unknown()));
      }
      assertThat(monitor.issues(300)).isEmpty();
      ready(id);
      var third = claim(id);
      run(third);
      run(report(id, third.attemptId(), WalletGateway.Result.unknown()));
      assertThat(monitor.issues(300))
          .extracting(a -> a.kind())
          .containsExactly("WITHDRAWAL_REPEATED_UNKNOWN");
      assertThat(alerts.detect(300)).isEqualTo(1);
      assertThat(alerts.detect(300)).isZero();
      ready(id);
      var fourth = claim(id);
      run(fourth);
      assertThat(monitor.issues(300)).hasSize(1); // RUNNING은 완료된 결과가 아닙니다.
      run(
          report(
              id,
              fourth.attemptId(),
              new WalletGateway.Result(WalletGateway.Outcome.ACCEPTED, "sim-monitor")));
      assertThat(monitor.issues(300)).isEmpty();
      ready(id);
      var fifth = claim(id);
      run(fifth);
      run(
          report(
              id,
              fifth.attemptId(),
              new WalletGateway.Result(WalletGateway.Outcome.CONFIRMED, "sim-monitor")));
      sql.update(
          "UPDATE exchange.withdrawal_attempts SET started_at=clock_timestamp()-interval '1 day'"
              + " WHERE withdrawal_id=?",
          id);
      assertThat(monitor.issues(300)).isEmpty();
      assertThat(alerts.detect(300)).isZero();
      assertLedgerAndReservations();
    } finally {
      sql.execute("TRUNCATE exchange.operational_alerts");
    }
  }
}
