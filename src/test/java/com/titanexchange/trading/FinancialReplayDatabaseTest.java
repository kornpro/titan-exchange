package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.replay.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
    properties = {
      "titan.trading.record-matching-replay=true",
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050"
    })
class FinancialReplayDatabaseTest extends TradingDatabaseSupport {
  private static final UUID ADMIN = uuid(71);
  @Autowired FinancialReplayService financial;
  @Autowired BalanceDecisionService decisions;

  @BeforeEach
  void operator() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://test','financial-operator')",
        uuid(72));
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'금융 복구 담당자')",
        ADMIN,
        uuid(72));
  }

  @Test
  void depositAndWithdrawalReservationUseTheSameFinancialJournal() throws Exception {
    UUID system = uuid(90), clearing = uuid(80);
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'SYSTEM','test','observer')",
        system);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES(?,'EXTERNAL_CLEARING','ACTIVE')",
        clearing);
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules"
            + " VALUES('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    sql.update(
        "INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo)"
            + " VALUES(gen_random_uuid(),?,'TQUOTE','SIM','sim-buyer','memo')",
        BUYER);
    financial.initialize(ADMIN, "입출금 전 기준");
    var engine = new TradingEngine(service, dataSource, 16, false);
    engine.start();
    try {
      var deposit =
          engine
              .submit(
                  new ObserveDeposit(
                      system,
                      "observe",
                      "TQUOTE",
                      "tx",
                      0,
                      "sim-buyer",
                      "memo",
                      new java.math.BigDecimal("20"),
                      3,
                      true))
              .await(Duration.ofSeconds(10));
      assertThat(
              engine
                  .submit(new CreditDeposit(system, "credit", deposit.depositId()))
                  .await(Duration.ofSeconds(10))
                  .code())
          .isEqualTo("DEPOSIT_CREDITED");
      var withdrawal =
          engine
              .submit(
                  new RequestWithdrawal(
                      BUYER_ACTOR,
                      "withdraw",
                      "TQUOTE",
                      "sim-recipient",
                      "",
                      new java.math.BigDecimal("10")))
              .await(Duration.ofSeconds(10));
      assertThat(withdrawal.code()).isEqualTo("WITHDRAWAL_REQUESTED");
      assertThat(financial.compare().status()).isEqualTo("MATCH");
      engine
          .submit(new CancelWithdrawal(BUYER_ACTOR, "cancel-withdraw", withdrawal.withdrawalId()))
          .await(Duration.ofSeconds(10));
      assertThat(financial.compare().status()).isEqualTo("MATCH");
    } finally {
      engine.stop();
    }
    balance(clearing, "TQUOTE", "-20", "0");
    balance(BUYER, "TQUOTE", "1020", "0");
    sql.update("DELETE FROM exchange.command_results");
    assertThat(financial.restore(ADMIN, UUID.randomUUID(), 4, "입출금 응답 복구").repairedResponses())
        .isEqualTo(4);
    assertThat(financial.compare().status()).isEqualTo("MATCH");
  }

  @Test
  void reconstructsFeesPartialFillAndCancellationThenRepairsBalancesAndResponses()
      throws Exception {
    sql.update("UPDATE exchange.market_rules SET fee_rate=0.001");
    assertThat(financial.initialize(ADMIN, "원장과 대사를 마친 기준 잔고")).isZero();
    var sell = place(SELLER_ACTOR, "sell", Side.SELL, "100", "2");
    var buy = place(BUYER_ACTOR, "buy", Side.BUY, "100", "0.5");
    var engine = new TradingEngine(service, dataSource, 16, false);
    engine.start();
    try {
      engine
          .submit(new CancelOrder(SELLER_ACTOR, "cancel", sell.orderId()))
          .await(Duration.ofSeconds(10));
      assertThat(financial.compare().status()).isEqualTo("MATCH");
      assertThatThrownBy(() -> financial.restore(ADMIN, UUID.randomUUID(), 3, "복구"))
          .hasMessage("FINANCIAL_ENGINE_RUNNING");
    } finally {
      engine.stop();
    }
    balance(FEE, "TQUOTE", "0.1", "0");
    int ledger = count("ledger_entries");
    int outbox = count("outbox");
    sql.update(
        "UPDATE exchange.balances SET available=available+7 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    sql.update("DELETE FROM exchange.command_results WHERE command_id=?", buy.commandId());
    var report = financial.compare();
    assertThat(report.status()).isEqualTo("MISMATCH");
    assertThat(report.balanceDifferences()).isEqualTo(1);
    assertThat(report.responseDifferences()).isEqualTo(1);
    UUID request = UUID.randomUUID();
    var restored = financial.restore(ADMIN, request, 3, "조회 잔고와 재요청 응답 복구");
    assertThat(restored.repairedBalances()).isEqualTo(1);
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    assertThat(place(BUYER_ACTOR, "buy", Side.BUY, "100", "0.5")).isEqualTo(buy);
    assertThat(count("commands")).isEqualTo(3);
    assertThat(count("ledger_entries")).isEqualTo(ledger);
    assertThat(count("outbox")).isEqualTo(outbox);
    assertThat(financial.restore(ADMIN, request, 3, "조회 잔고와 재요청 응답 복구")).isEqualTo(restored);
    assertThatThrownBy(() -> financial.restore(ADMIN, request, 3, "다른 요청"))
        .hasMessage("FINANCIAL_REQUEST_CONFLICT");
    assertLedgerAndReservations();
  }

  @Test
  void rechecksRecordedBalanceDecisionIncludingFeesAndRejection() {
    sql.update("UPDATE exchange.market_rules SET fee_rate=0.001");
    place(BUYER_ACTOR, "reject", Side.BUY, "100", "10");
    assertThat(decisions.compare(1).accepted()).isFalse();
    assertThat(decisions.compare(1).required()).isEqualByComparingTo("1001");
    place(SELLER_ACTOR, "sell", Side.SELL, "100", "2");
    assertThat(decisions.compare(2).required()).isEqualByComparingTo("2");
    assertThat(decisions.compare(2).status()).isEqualTo("MATCH");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThat(decisions.compare(3).accepted()).isTrue();
    assertThat(decisions.compare(1).status()).isEqualTo("MATCH");
    sql.update(
        "UPDATE exchange.balance_decision_replay SET"
            + " body=jsonb_set(body::jsonb,'{accepted}','true')::text WHERE sequence=1");
    sql.update(
        "UPDATE exchange.balance_decision_replay SET"
            + " checksum=encode(sha256(convert_to(body,'UTF8')),'hex') WHERE sequence=1");
    assertThat(decisions.compare(1).status()).isEqualTo("MISMATCH");
    sql.update("UPDATE exchange.balance_decision_replay SET checksum='damaged' WHERE sequence=1");
    assertThatThrownBy(() -> decisions.compare(1)).hasMessage("REPLAY_CHECKSUM_MISMATCH");
  }

  @Test
  void sourceDamageAndStaleSequencePreventRestoration() {
    financial.initialize(ADMIN, "기준");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThatThrownBy(() -> financial.restore(ADMIN, UUID.randomUUID(), 0, "복구"))
        .hasMessage("FINANCIAL_STATE_CHANGED");
    sql.update("UPDATE exchange.orders SET limit_price=101");
    assertThat(financial.compare().restorable()).isFalse();
    assertThatThrownBy(() -> financial.restore(ADMIN, UUID.randomUUID(), 1, "복구"))
        .hasMessage("FINANCIAL_SOURCE_MISMATCH");
    sql.update("UPDATE exchange.orders SET limit_price=100");
    sql.update("UPDATE exchange.ledger_entries SET amount=amount+1 WHERE bucket='AVAILABLE'");
    assertThatThrownBy(() -> financial.restore(ADMIN, UUID.randomUUID(), 1, "복구"))
        .hasMessage("FINANCIAL_LEDGER_MISMATCH");
    assertThat(count("financial_replay_restorations")).isZero();
  }

  @Test
  void auditFailureRollsBackBalanceAndResponseRepairsTogether() {
    financial.initialize(ADMIN, "기준");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    sql.update(
        "UPDATE exchange.balances SET available=901 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    sql.update("DELETE FROM exchange.command_results");
    sql.execute(
        "ALTER TABLE exchange.financial_replay_restorations ADD CONSTRAINT"
            + " test_financial_audit_failure CHECK(false)");
    try {
      assertThatThrownBy(() -> financial.restore(ADMIN, UUID.randomUUID(), 1, "복구"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      balance(BUYER, "TQUOTE", "901", "100");
      assertThat(count("command_results")).isZero();
      assertThat(count("financial_replay_restorations")).isZero();
    } finally {
      sql.execute(
          "ALTER TABLE exchange.financial_replay_restorations DROP CONSTRAINT"
              + " test_financial_audit_failure");
    }
  }

  @Test
  void missingOrDamagedJournalStopsAndRecordFailureRollsBackTrading() {
    financial.initialize(ADMIN, "기준");
    sql.execute(
        "ALTER TABLE exchange.financial_replay_journal ADD CONSTRAINT test_financial_record_failure"
            + " CHECK(false)");
    try {
      assertThatThrownBy(() -> place(BUYER_ACTOR, "fail", Side.BUY, "100", "1"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(count("commands")).isZero();
      balance(BUYER, "TQUOTE", "1000", "0");
    } finally {
      sql.execute(
          "ALTER TABLE exchange.financial_replay_journal DROP CONSTRAINT"
              + " test_financial_record_failure");
    }
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    sql.update("UPDATE exchange.financial_replay_journal SET checksum='damaged'");
    assertThatThrownBy(financial::compare).hasMessage("REPLAY_CHECKSUM_MISMATCH");
    sql.update("DELETE FROM exchange.financial_replay_journal");
    assertThatThrownBy(financial::compare).hasMessage("FINANCIAL_JOURNAL_GAP");
  }

  @Test
  void explicitBaselineIncludesEarlierResponsesAndIsNotSilentlyReplaced() {
    place(BUYER_ACTOR, "before", Side.BUY, "100", "1");
    assertThat(count("financial_replay_journal")).isZero();
    assertThat(financial.initialize(ADMIN, "기준")).isEqualTo(1);
    place(BUYER_ACTOR, "after", Side.BUY, "90", "1");
    assertThat(financial.initialize(ADMIN, "재시도")).isEqualTo(1);
    assertThat(count("financial_replay_journal")).isEqualTo(1);
    sql.update("DELETE FROM exchange.command_results");
    assertThat(financial.restore(ADMIN, UUID.randomUUID(), 2, "응답 복구").repairedResponses())
        .isEqualTo(2);
    assertThat(financial.compare().status()).isEqualTo("MATCH");
  }

  @Test
  void decisionRecordFailureRollsBackRejectedCommand() {
    sql.execute(
        "ALTER TABLE exchange.balance_decision_replay ADD CONSTRAINT test_decision_failure"
            + " CHECK(false)");
    try {
      assertThatThrownBy(() -> place(BUYER_ACTOR, "reject", Side.BUY, "100", "20"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(count("commands")).isZero();
      assertThat(count("outbox")).isZero();
    } finally {
      sql.execute(
          "ALTER TABLE exchange.balance_decision_replay DROP CONSTRAINT test_decision_failure");
    }
  }
}
