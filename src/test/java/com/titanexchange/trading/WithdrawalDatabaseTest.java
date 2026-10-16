package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

class WithdrawalDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN_ACTOR = uuid(91);
  static final UUID ADMIN = uuid(92);
  TradingEngine engine;

  @BeforeEach
  void start() {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','test','withdrawal-operator')",
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'test operator')",
        ADMIN,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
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
    sql.execute("DROP TRIGGER IF EXISTS test_fail_audit ON exchange.admin_audit_logs");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_audit()");
  }

  RequestWithdrawal request(String key, String amount) {
    return new RequestWithdrawal(
        BUYER_ACTOR, key, "TQUOTE", "sim-recipient", "", new BigDecimal(amount));
  }

  AdminWithdrawalDecision decision(String key, UUID id, AdminWithdrawalDecision.Action action) {
    return new AdminWithdrawalDecision(ADMIN_ACTOR, key, id, ADMIN, action, "확인 완료", "127.0.0.1");
  }

  OrderOutcome run(TradingRequest request) throws Exception {
    return engine.submit(request).await(Duration.ofSeconds(5));
  }

  @Test
  void duplicateRequestAndCancelReleaseMoneyOnlyOnceAfterRestart() throws Exception {
    var request = request("request", "10");
    var first = run(request);
    assertThat(first.code()).isEqualTo("WITHDRAWAL_REQUESTED");
    assertThat(first.withdrawalId()).isNotNull();
    balance(BUYER, "TQUOTE", "989", "11");
    var tickets = new ArrayList<OrderTicket>();
    for (int i = 0; i < 12; i++) tickets.add(engine.submit(request));
    for (var ticket : tickets) assertThat(ticket.await(Duration.ofSeconds(5))).isEqualTo(first);
    restart();
    assertThat(run(request)).isEqualTo(first);
    var cancel = new CancelWithdrawal(BUYER_ACTOR, "cancel", first.withdrawalId());
    var canceled = run(cancel);
    assertThat(canceled.status()).isEqualTo("CANCELED");
    assertThat(run(cancel)).isEqualTo(canceled);
    assertThat(run(new CancelWithdrawal(BUYER_ACTOR, "cancel-again", first.withdrawalId())).code())
        .isEqualTo("WITHDRAWAL_STATE_CONFLICT");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(count("withdrawals")).isEqualTo(1);
    assertThat(count("ledger_transactions")).isEqualTo(2);
    assertThat(count("transfer_events")).isEqualTo(2);
    assertThat(count("outbox")).isZero();
    assertLedgerAndReservations();
  }

  @Test
  void approvalKeepsReservationAndPreventsCustomerCancel() throws Exception {
    var first = run(request("request", "10"));
    var approve = decision("approve", first.withdrawalId(), AdminWithdrawalDecision.Action.APPROVE);
    var approved = run(approve);
    assertThat(approved.status()).isEqualTo("APPROVED");
    assertThat(run(approve)).isEqualTo(approved);
    assertThat(run(new CancelWithdrawal(BUYER_ACTOR, "cancel", first.withdrawalId())).code())
        .isEqualTo("WITHDRAWAL_STATE_CONFLICT");
    balance(BUYER, "TQUOTE", "989", "11");
    assertThat(count("ledger_transactions")).isEqualTo(1);
    assertThat(count("admin_audit_logs")).isEqualTo(1);
    restart();
    assertLedgerAndReservations();
  }

  @Test
  void rejectionReturnsOriginalFeeEvenWhenRulesChange() throws Exception {
    var first = run(request("request", "10"));
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',2,3,3,1,1000,2,CURRENT_TIMESTAMP)");
    var reject = decision("reject", first.withdrawalId(), AdminWithdrawalDecision.Action.REJECT);
    assertThat(run(reject).status()).isEqualTo("REJECTED");
    run(reject);
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(sql.queryForObject("SELECT fee FROM exchange.withdrawals", BigDecimal.class))
        .isEqualByComparingTo("1");
    assertThat(count("admin_audit_logs")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void wrongOwnerAndMissingPermissionCannotChangeWithdrawal() throws Exception {
    var first = run(request("request", "10"));
    var other = run(new CancelWithdrawal(SELLER_ACTOR, "other-cancel", first.withdrawalId()));
    assertThat(other.code()).isEqualTo("WITHDRAWAL_NOT_FOUND");
    assertThat(other.status()).isNull();
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='VIEWER'",
        ADMIN);
    assertThatThrownBy(
            () ->
                run(
                    decision(
                        "approve", first.withdrawalId(), AdminWithdrawalDecision.Action.APPROVE)))
        .hasCauseInstanceOf(OrderRequestException.class);
    assertThat(sql.queryForObject("SELECT status FROM exchange.withdrawals", String.class))
        .isEqualTo("REQUESTED");
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.admin_audit_logs", String.class))
        .isEqualTo("REJECTED");
    balance(BUYER, "TQUOTE", "989", "11");
  }

  @Test
  void insufficientInvalidAndBlockedRequestsDoNotReserve() throws Exception {
    assertThat(run(request("too-much", "1000")).code()).isEqualTo("INSUFFICIENT_BALANCE");
    assertThat(run(request("precision", "1.001")).code()).isEqualTo("INVALID_WITHDRAWAL_AMOUNT");
    assertThat(run(request("minimum", "0.5")).code()).isEqualTo("INVALID_WITHDRAWAL_AMOUNT");
    sql.execute("UPDATE exchange.transfer_networks SET enabled=false WHERE code='SIM'");
    assertThat(run(request("disabled", "10")).code()).isEqualTo("WITHDRAWAL_DISABLED");
    sql.execute("UPDATE exchange.transfer_networks SET enabled=true WHERE code='SIM'");
    sql.update("UPDATE exchange.accounts SET status='TRADING_BLOCKED' WHERE id=?", BUYER);
    assertThat(run(request("blocked", "10")).code()).isEqualTo("ACCOUNT_TRADING_BLOCKED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(count("withdrawals")).isZero();
    assertThat(count("ledger_entries")).isZero();
  }

  @Test
  void orderAndWithdrawalCannotSpendTheSameAvailableBalance() throws Exception {
    var withdrawal = CompletableFuture.supplyAsync(() -> engine.submit(request("withdraw", "800")));
    var order =
        CompletableFuture.supplyAsync(
            () ->
                engine.submit(
                    new PlaceOrder(
                        BUYER_ACTOR,
                        "order",
                        MARKET,
                        Side.BUY,
                        new BigDecimal("800"),
                        BigDecimal.ONE)));
    var results =
        List.of(
            withdrawal.get().await(Duration.ofSeconds(5)),
            order.get().await(Duration.ofSeconds(5)));
    assertThat(results).filteredOn(r -> r.code().equals("INSUFFICIENT_BALANCE")).hasSize(1);
    assertThat(results)
        .filteredOn(
            r -> r.code().equals("WITHDRAWAL_REQUESTED") || r.code().equals("ORDER_ACCEPTED"))
        .hasSize(1);
    assertLedgerAndReservations();
  }

  @Test
  void concurrentApprovalAndCancelHaveOneWinner() throws Exception {
    var first = run(request("request", "10"));
    var cancel =
        CompletableFuture.supplyAsync(
            () -> engine.submit(new CancelWithdrawal(BUYER_ACTOR, "cancel", first.withdrawalId())));
    var approve =
        CompletableFuture.supplyAsync(
            () ->
                engine.submit(
                    decision(
                        "approve", first.withdrawalId(), AdminWithdrawalDecision.Action.APPROVE)));
    var results =
        List.of(
            cancel.get().await(Duration.ofSeconds(5)), approve.get().await(Duration.ofSeconds(5)));
    assertThat(results).filteredOn(r -> r.code().equals("WITHDRAWAL_STATE_CONFLICT")).hasSize(1);
    String status = sql.queryForObject("SELECT status FROM exchange.withdrawals", String.class);
    if (status.equals("CANCELED")) balance(BUYER, "TQUOTE", "1000", "0");
    else {
      assertThat(status).isEqualTo("APPROVED");
      balance(BUYER, "TQUOTE", "989", "11");
    }
    assertThat(count("transfer_events")).isEqualTo(2);
    assertThat(count("admin_audit_logs")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void changedPayloadWithSameKeyIsRejected() throws Exception {
    var first = run(request("request", "10"));
    assertThatThrownBy(() -> run(request("request", "11")))
        .hasCauseInstanceOf(OrderRequestException.class);
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    balance(BUYER, "TQUOTE", "989", "11");
    assertThat(count("commands")).isEqualTo(1);
    assertThat(run(request("request", "10"))).isEqualTo(first);
  }

  @Test
  void zeroFeeReservationCanBeCanceledAfterAccountIsBlocked() throws Exception {
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',2,3,3,1,1000,0,CURRENT_TIMESTAMP)");
    var first = run(request("request", "10"));
    balance(BUYER, "TQUOTE", "990", "10");
    sql.update("UPDATE exchange.accounts SET status='TRADING_BLOCKED' WHERE id=?", BUYER);
    assertThat(run(new CancelWithdrawal(BUYER_ACTOR, "cancel", first.withdrawalId())).status())
        .isEqualTo("CANCELED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }

  @Test
  void auditFailureRollsBackReleaseThenSameRequestCanRetry() throws Exception {
    var first = run(request("request", "10"));
    var reject = decision("reject", first.withdrawalId(), AdminWithdrawalDecision.Action.REJECT);
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test withdrawal audit rollback'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_audit BEFORE INSERT ON exchange.admin_audit_logs FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_audit()");
    assertThatThrownBy(() -> run(reject)).isInstanceOf(ExecutionException.class);
    engine.stop();
    balance(BUYER, "TQUOTE", "989", "11");
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("ledger_transactions")).isEqualTo(1);
    assertThat(sql.queryForObject("SELECT status FROM exchange.withdrawals", String.class))
        .isEqualTo("REQUESTED");
    sql.execute("DROP TRIGGER test_fail_audit ON exchange.admin_audit_logs");
    restart();
    assertThat(run(reject).status()).isEqualTo("REJECTED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }
}
