package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.reconciliation.*;
import com.titanexchange.withdrawal.WalletGateway;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
    properties = "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050")
class TransferCheckDatabaseTest extends TradingDatabaseSupport {
  static final UUID SYSTEM = uuid(90),
      CLEARING = uuid(80),
      ADMIN_ACTOR = uuid(91),
      ADMIN = uuid(92);
  @Autowired TransferCheckService checks;
  @Autowired TransferCheckMapper mapper;
  @Autowired OrderCheckMapper reservations;
  TradingEngine engine;

  @BeforeEach
  void start() {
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
    sql.update(
        "INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo)"
            + " VALUES (gen_random_uuid(),?,'TQUOTE','SIM','buyer','')",
        BUYER);
    engine = new TradingEngine(service, dataSource, 100, false);
    engine.start();
  }

  @AfterEach
  void stop() {
    if (engine != null) engine.stop();
  }

  @Test
  void checksDetectedCreditedReviewAndHeldWithoutChangingMoney() throws Exception {
    UUID id = run(observation("detect", "tx", 1, true, "buyer")).depositId();
    assertThat(checks.check("DEPOSIT", id).passed()).isTrue();
    run(observation("confirm", "tx", 3, true, "buyer"));
    run(new CreditDeposit(SYSTEM, "credit", id));
    assertThat(checks.check("DEPOSIT", id).passed()).isTrue();
    run(observation("invalidate", "tx", 3, false, "buyer"));
    var review = checks.check("DEPOSIT", id);
    assertThat(review.status()).isEqualTo("REVIEW_REQUIRED");
    assertThat(review.passed()).isTrue();
    UUID held = run(observation("held", "unknown-tx", 3, true, "unknown")).depositId();
    assertThat(checks.check("DEPOSIT", held).passed()).isTrue();
    balance(BUYER, "TQUOTE", "1020", "0");
    balance(CLEARING, "TQUOTE", "-20", "0");
    assertThat(count("ledger_transactions")).isEqualTo(1);
  }

  @Test
  void catchesWrongRecipientAndBalancedWrongAmounts() throws Exception {
    UUID id = credited();
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code) VALUES"
            + " (?,'CUSTOMER','TQUOTE') ON CONFLICT DO NOTHING",
        SELLER);
    sql.update("UPDATE exchange.ledger_entries SET account_id=? WHERE amount>0", SELLER);
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
    sql.update("UPDATE exchange.ledger_entries SET account_id=? WHERE amount>0", BUYER);
    sql.execute("UPDATE exchange.ledger_entries SET amount=amount*2");
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
    balance(BUYER, "TQUOTE", "1020", "0");
  }

  @Test
  void catchesDuplicateEmptyAndMissingLedgers() throws Exception {
    UUID id = credited();
    sql.execute(
        "INSERT INTO exchange.ledger_transactions(recorded_at,id,command_id,operation_index,type)"
            + " SELECT recorded_at,gen_random_uuid(),command_id,999,type FROM"
            + " exchange.ledger_transactions");
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
    sql.execute("DELETE FROM exchange.ledger_transactions WHERE operation_index=999");
    sql.execute(
        "INSERT INTO"
            + " exchange.ledger_entries(recorded_at,id,ledger_transaction_id,entry_index,account_id,asset_code,bucket,amount)"
            + " SELECT"
            + " recorded_at,gen_random_uuid(),ledger_transaction_id,entry_index+100,account_id,asset_code,bucket,amount"
            + " FROM exchange.ledger_entries");
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
    sql.execute("DELETE FROM exchange.ledger_entries");
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
    sql.execute("DELETE FROM exchange.ledger_transactions");
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
  }

  @Test
  void catchesUnexpectedLedgerBeforeCredit() throws Exception {
    UUID id = run(observation("detect", "tx", 1, true, "buyer")).depositId();
    sql.update(
        "INSERT INTO exchange.ledger_transactions(recorded_at,id,command_id,operation_index,type)"
            + " SELECT c.recorded_at,gen_random_uuid(),c.id,1,'DEPOSIT_CREDIT' FROM"
            + " exchange.commands c JOIN exchange.transfer_events e ON e.command_id=c.id WHERE"
            + " e.deposit_id=?",
        id);
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
  }

  @Test
  void checksReservationCancelRejectAndAggregateBalance() throws Exception {
    UUID first = requested("one"), second = requested("two");
    assertThat(checks.check("WITHDRAWAL", first).passed()).isTrue();
    assertThat(checks.check("WITHDRAWAL", second).passed()).isTrue();
    sql.update(
        "UPDATE exchange.balances SET reserved=reserved+1 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    assertThat(checks.check("WITHDRAWAL", first).passed()).isFalse();
    sql.update(
        "UPDATE exchange.balances SET reserved=reserved-1 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    run(new CancelWithdrawal(BUYER_ACTOR, "cancel", first));
    decide(second, AdminWithdrawalDecision.Action.REJECT);
    assertThat(checks.check("WITHDRAWAL", first).passed()).isTrue();
    assertThat(checks.check("WITHDRAWAL", second).passed()).isTrue();
    balance(BUYER, "TQUOTE", "1000", "0");
    sql.execute(
        "DELETE FROM exchange.ledger_entries WHERE ledger_transaction_id IN (SELECT id FROM"
            + " exchange.ledger_transactions WHERE type='WITHDRAWAL_RELEASE')");
    assertThat(checks.check("WITHDRAWAL", first).passed()).isFalse();
  }

  @Test
  void checksConfirmedFailedAndZeroFeeSettlement() throws Exception {
    UUID first = requested("paid");
    finish(first, WalletGateway.Outcome.CONFIRMED, "paid-tx");
    assertThat(checks.check("WITHDRAWAL", first).passed()).isTrue();
    UUID failed = requested("failed");
    finish(failed, WalletGateway.Outcome.REJECTED, null);
    assertThat(checks.check("WITHDRAWAL", failed).status()).isEqualTo("FAILED");
    assertThat(checks.check("WITHDRAWAL", failed).passed()).isTrue();
    sql.execute("UPDATE exchange.asset_transfer_rules SET withdrawal_fee=0");
    UUID free = requested("free");
    finish(free, WalletGateway.Outcome.CONFIRMED, "free-tx");
    assertThat(checks.check("WITHDRAWAL", free).passed()).isTrue();
    sql.update("UPDATE exchange.ledger_entries SET account_id=? WHERE account_id=?", BUYER, FEE);
    assertThat(checks.check("WITHDRAWAL", first).passed()).isFalse();
    assertThat(checks.check("WITHDRAWAL", free).passed()).isTrue();
  }

  @Test
  void snapshotIsConsistentAcrossConcurrentCommit() throws Exception {
    UUID id = credited();
    var changingMapper =
        new TransferCheckMapper() {
          public Target find(UUID transferId, String kind) {
            var result = mapper.find(transferId, kind);
            java.util.concurrent.CompletableFuture.runAsync(
                    () -> sql.execute("UPDATE exchange.ledger_entries SET amount=amount*2"))
                .join();
            return result;
          }

          public Differences differences(
              UUID transferId, String kind, String clearing, String fee) {
            return mapper.differences(transferId, kind, clearing, fee);
          }
        };
    var concurrent =
        new TransferCheckService(
            changingMapper, reservations, transactionManager, CLEARING.toString(), FEE.toString());
    assertThat(concurrent.check("DEPOSIT", id).passed()).isTrue();
    assertThat(checks.check("DEPOSIT", id).passed()).isFalse();
  }

  @Test
  void missingTransferAndMissingConfigurationDoNotPassAsNormal() throws Exception {
    assertThat(checks.check("DEPOSIT", uuid(999))).isNull();
    assertThat(checks.check("WITHDRAWAL", uuid(999))).isNull();
    assertThatThrownBy(() -> checks.check("OTHER", uuid(999)))
        .isInstanceOf(IllegalArgumentException.class);
    UUID id = credited();
    var unconfigured = new TransferCheckService(mapper, reservations, transactionManager, "", "");
    assertThat(unconfigured.check("DEPOSIT", id).passed()).isFalse();
  }

  ObserveDeposit observation(
      String key, String hash, int confirmations, boolean valid, String address) {
    return new ObserveDeposit(
        SYSTEM, key, "TQUOTE", hash, 0, address, "", new BigDecimal("20"), confirmations, valid);
  }

  UUID credited() throws Exception {
    UUID id = run(observation("observe", "tx", 3, true, "buyer")).depositId();
    run(new CreditDeposit(SYSTEM, "credit", id));
    assertThat(checks.check("DEPOSIT", id).passed()).isTrue();
    return id;
  }

  UUID requested(String key) throws Exception {
    return run(new RequestWithdrawal(
            BUYER_ACTOR, key, "TQUOTE", "sim-recipient", "", new BigDecimal("10")))
        .withdrawalId();
  }

  void decide(UUID id, AdminWithdrawalDecision.Action action) throws Exception {
    run(
        new AdminWithdrawalDecision(
            ADMIN_ACTOR, UUID.randomUUID().toString(), id, ADMIN, action, "확인", "127.0.0.1"));
  }

  void finish(UUID id, WalletGateway.Outcome outcome, String transactionId) throws Exception {
    decide(id, AdminWithdrawalDecision.Action.APPROVE);
    assertThat(checks.check("WITHDRAWAL", id).passed()).isTrue();
    UUID attempt = UUID.randomUUID();
    run(new ClaimWithdrawal(SYSTEM, "claim-" + attempt, id, attempt));
    assertThat(checks.check("WITHDRAWAL", id).passed()).isTrue();
    run(
        new ReportWithdrawal(
            SYSTEM,
            "report-" + attempt,
            id,
            attempt,
            new WalletGateway.Result(outcome, transactionId)));
  }

  OrderOutcome run(TradingRequest request) throws Exception {
    return engine.submit(request).await(Duration.ofSeconds(5));
  }
}
