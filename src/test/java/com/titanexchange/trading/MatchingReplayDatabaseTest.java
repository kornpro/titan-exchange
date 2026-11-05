package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.replay.MatchingReplayService;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "titan.trading.record-matching-replay=true")
class MatchingReplayDatabaseTest extends TradingDatabaseSupport {
  @Autowired MatchingReplayService replay;

  @Test
  void chainChecksRejectionAndAlreadyClosedCancellationWithoutChangingMoney() throws Exception {
    var sell = place(SELLER_ACTOR, "nochange-sell", Side.SELL, "100", "2");
    place(BUYER_ACTOR, "nochange-reject", Side.BUY, "100", "20");
    try (var resource = new EngineResource()) {
      resource
          .engine
          .submit(new CancelOrder(SELLER_ACTOR, "first-cancel", sell.orderId()))
          .await(Duration.ofSeconds(10));
      var closed = new CancelOrder(SELLER_ACTOR, "closed-cancel", sell.orderId());
      assertThat(resource.engine.submit(closed).await(Duration.ofSeconds(10)).code())
          .isEqualTo("ORDER_ALREADY_CLOSED");
      resource.engine.submit(closed).await(Duration.ofSeconds(10));
    }
    place(BUYER_ACTOR, "after-nochange", Side.BUY, "90", "1");
    int ledger = count("ledger_entries");
    int outbox = count("outbox");
    assertThat(replay.compareChain(1, 5).status()).isEqualTo("MATCH");
    assertThat(replay.compareChain(1, 5).completed()).isEqualTo(5);
    assertThat(replay.compareChain(2, 5).status()).isEqualTo("START_STATE_REQUIRED");
    assertThat(count("matching_replay_no_changes")).isEqualTo(2);
    assertThat(count("ledger_entries")).isEqualTo(ledger);
    assertThat(count("outbox")).isEqualTo(outbox);
    assertLedgerAndReservations();
    sql.update(
        "UPDATE exchange.matching_replay_no_changes SET"
            + " body=jsonb_set(body::jsonb,'{orders}','[]'::jsonb)::text WHERE sequence=2");
    sql.update(
        "UPDATE exchange.matching_replay_no_changes SET"
            + " checksum=encode(sha256(convert_to(body,'UTF8')),'hex') WHERE sequence=2");
    assertThat(replay.compareChain(1, 5).status()).isEqualTo("STATE_MISMATCH");
    assertThat(replay.compareChain(1, 5).stoppedAt()).isEqualTo(2);
    sql.update(
        "UPDATE exchange.matching_replay_no_changes SET checksum='damaged' WHERE sequence=2");
    assertThat(replay.compareChain(1, 5).status()).isEqualTo("RECORD_INVALID");
    sql.update("DELETE FROM exchange.matching_replay_no_changes WHERE sequence=2");
    assertThat(replay.compareChain(1, 5).status()).isEqualTo("NOT_RECORDED");
  }

  @Test
  void noChangeEvidenceFailureRollsBackRejectedCommand() {
    sql.execute(
        "ALTER TABLE exchange.matching_replay_no_changes ADD CONSTRAINT test_no_change_failure"
            + " CHECK(false)");
    try {
      assertThatThrownBy(() -> place(BUYER_ACTOR, "reject-record-failure", Side.BUY, "100", "20"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(count("commands")).isZero();
      assertThat(count("matching_replay_no_changes")).isZero();
      assertThat(count("ledger_entries")).isZero();
      assertThat(count("outbox")).isZero();
      balance(BUYER, "TQUOTE", "1000", "0");
    } finally {
      sql.execute(
          "ALTER TABLE exchange.matching_replay_no_changes DROP CONSTRAINT test_no_change_failure");
    }
  }

  @Test
  void chainReplaysPartialFillCancellationAndNextOrder() throws Exception {
    var sell = place(SELLER_ACTOR, "cancel-sell", Side.SELL, "100", "2");
    place(BUYER_ACTOR, "partial", Side.BUY, "100", "0.5");
    try (var resource = new EngineResource()) {
      var cancel = new CancelOrder(SELLER_ACTOR, "cancel", sell.orderId());
      assertThat(resource.engine.submit(cancel).await(Duration.ofSeconds(10)).code())
          .isEqualTo("ORDER_CANCELED");
      resource.engine.submit(cancel).await(Duration.ofSeconds(10));
    }
    place(BUYER_ACTOR, "after-cancel", Side.BUY, "100", "0.5");
    int ledger = count("ledger_entries");
    int outbox = count("outbox");
    var result = replay.compareChain(1, 4);
    assertThat(result.status()).isEqualTo("MATCH");
    assertThat(result.completed()).isEqualTo(4);
    assertThat(replay.compareChain(3, 4).status()).isEqualTo("MATCH");
    assertThat(count("matching_replay_cancellations")).isEqualTo(1);
    assertThat(count("ledger_entries")).isEqualTo(ledger);
    assertThat(count("outbox")).isEqualTo(outbox);
    assertLedgerAndReservations();
    sql.update(
        "UPDATE exchange.matching_replay_cancellations SET"
            + " body=jsonb_set(body::jsonb,'{target,remainingQuantity}','1.25'::jsonb)::text");
    sql.update(
        "UPDATE exchange.matching_replay_cancellations SET"
            + " checksum=encode(sha256(convert_to(body,'UTF8')),'hex')");
    assertThat(replay.compareChain(1, 4).status()).isEqualTo("STATE_MISMATCH");
    assertThat(replay.compareChain(1, 4).stoppedAt()).isEqualTo(3);
    sql.update("UPDATE exchange.matching_replay_cancellations SET checksum='damaged'");
    assertThat(replay.compareChain(1, 4).status()).isEqualTo("RECORD_INVALID");
    sql.update("DELETE FROM exchange.matching_replay_cancellations");
    assertThat(replay.compareChain(1, 4).status()).isEqualTo("NOT_RECORDED");
  }

  @Test
  void cancellationRecordingFailureRollsBackFinancialCancellation() throws Exception {
    var sell = place(SELLER_ACTOR, "cancel-failure", Side.SELL, "100", "2");
    int ledger = count("ledger_entries");
    sql.execute(
        "ALTER TABLE exchange.matching_replay_cancellations ADD CONSTRAINT"
            + " test_cancel_record_failure CHECK(false)");
    try (var resource = new EngineResource()) {
      assertThatThrownBy(
              () ->
                  resource
                      .engine
                      .submit(new CancelOrder(SELLER_ACTOR, "failure", sell.orderId()))
                      .await(Duration.ofSeconds(10)))
          .isInstanceOf(Exception.class);
      assertThat(count("commands")).isEqualTo(1);
      assertThat(count("matching_replay_cancellations")).isZero();
      assertThat(count("ledger_entries")).isEqualTo(ledger);
      assertThat(
              sql.queryForObject(
                  "SELECT status FROM exchange.orders WHERE id=?", String.class, sell.orderId()))
          .isEqualTo("OPEN");
      assertLedgerAndReservations();
    } finally {
      sql.execute(
          "ALTER TABLE exchange.matching_replay_cancellations DROP CONSTRAINT"
              + " test_cancel_record_failure");
    }
  }

  @Test
  void chainCarriesPartialFillsAcrossDatabaseDecimalScales() {
    place(SELLER_ACTOR, "sell-chain", Side.SELL, "100", "2");
    place(BUYER_ACTOR, "buy-chain-1", Side.BUY, "100.0", "0.5");
    place(BUYER_ACTOR, "buy-chain-2", Side.BUY, "100", "0.5");
    int ledger = count("ledger_entries");
    int outbox = count("outbox");
    var result = replay.compareChain(1, 3);
    assertThat(result.status()).isEqualTo("MATCH");
    assertThat(result.completed()).isEqualTo(3);
    assertThat(result.stoppedAt()).isNull();
    assertThat(count("ledger_entries")).isEqualTo(ledger);
    assertThat(count("outbox")).isEqualTo(outbox);
    // 다음 기록의 상태가 바뀌면 이어 온 상태를 덮어쓰지 않고 멈춥니다.
    sql.update(
        "UPDATE exchange.matching_replay_cases SET"
            + " body=jsonb_set(body::jsonb,'{orders,0,remainingQuantity}','1.75'::jsonb)::text"
            + " WHERE sequence=2");
    sql.update(
        "UPDATE exchange.matching_replay_cases SET"
            + " checksum=encode(sha256(convert_to(body,'UTF8')),'hex') WHERE sequence=2");
    var changed = replay.compareChain(1, 3);
    assertThat(changed.status()).isEqualTo("STATE_MISMATCH");
    assertThat(changed.completed()).isEqualTo(1);
    assertThat(changed.stoppedAt()).isEqualTo(2);
  }

  @Test
  void chainChecksRejectedCommandAndStopsAtMissingOrDamagedInput() {
    place(BUYER_ACTOR, "start", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "reject", Side.BUY, "100", "20");
    assertThat(replay.compareChain(1, 2).status()).isEqualTo("MATCH");
    assertThat(replay.compareChain(1, 2).completed()).isEqualTo(2);
    assertThat(replay.compareChain(3, 3).status()).isEqualTo("COMMAND_NOT_FOUND");
    sql.update("UPDATE exchange.matching_replay_cases SET checksum='damaged' WHERE sequence=1");
    assertThat(replay.compareChain(1, 2).status()).isEqualTo("RECORD_INVALID");
    sql.update("DELETE FROM exchange.matching_replay_cases WHERE sequence=1");
    assertThat(replay.compareChain(1, 2).status()).isEqualTo("NOT_RECORDED");
    assertThatThrownBy(() -> replay.compareChain(1, 101))
        .hasMessage("MATCHING_REPLAY_RANGE_INVALID");
  }

  @Test
  void rangeSeparatesRejectedCommandsMissingInputsAndFutureSequences() {
    place(BUYER_ACTOR, "accepted", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "rejected", Side.BUY, "100", "20");
    place(SELLER_ACTOR, "missing-input", Side.SELL, "110", "1");
    sql.update("DELETE FROM exchange.matching_replay_cases WHERE sequence=3");
    int ledger = count("ledger_entries");
    int outbox = count("outbox");
    var result = replay.compareRange(1, 4);
    assertThat(result.status()).isEqualTo("INCOMPLETE");
    assertThat(result.rows())
        .extracting(MatchingReplayService.Row::status)
        .containsExactly("MATCH", "NOT_APPLICABLE", "NOT_RECORDED", "COMMAND_NOT_FOUND");
    assertThat(replay.compareRange(2, 2).status()).isEqualTo("NO_APPLICABLE");
    assertThat(count("ledger_entries")).isEqualTo(ledger);
    assertThat(count("outbox")).isEqualTo(outbox);
    sql.update("UPDATE exchange.matching_replay_cases SET checksum='damaged' WHERE sequence=1");
    assertThat(replay.compareRange(1, 4).status()).isEqualTo("RECORD_INVALID");
    assertThat(replay.compareRange(1, 4).rows()).hasSize(4);
  }

  @Test
  void rangeLimitsAndLargeSequenceDoNotOverflow() {
    assertThatThrownBy(() -> replay.compareRange(0, 1)).hasMessage("MATCHING_REPLAY_RANGE_INVALID");
    assertThatThrownBy(() -> replay.compareRange(2, 1)).hasMessage("MATCHING_REPLAY_RANGE_INVALID");
    assertThatThrownBy(() -> replay.compareRange(1, 101))
        .hasMessage("MATCHING_REPLAY_RANGE_INVALID");
    assertThat(replay.compareRange(1, 100).rows()).hasSize(100);
    assertThat(replay.compareRange(Long.MAX_VALUE, Long.MAX_VALUE).status())
        .isEqualTo("INCOMPLETE");
  }

  @Test
  void recordedInputsRecalculatePartialFillWithoutWritingMoney() throws Exception {
    place(SELLER_ACTOR, "sell", Side.SELL, "100", "2");
    try (var resource = new EngineResource()) {
      resource
          .engine
          .submit(
              new PlaceOrder(
                  BUYER_ACTOR,
                  "buy",
                  MARKET,
                  Side.BUY,
                  new BigDecimal("100"),
                  new BigDecimal("0.5")))
          .await(Duration.ofSeconds(10));
    }
    int ledger = count("ledger_entries");
    assertThat(replay.compare(1).status()).isEqualTo("MATCH");
    assertThat(replay.compare(2).status()).isEqualTo("MATCH");
    assertThat(replay.compare(2).trades()).isEqualTo(1);
    assertThat(replay.compareRange(1, 2).status()).isEqualTo("MATCH");
    // 이후 주문이 들어와도 당시 입력으로 다시 계산합니다.
    place(BUYER_ACTOR, "later", Side.BUY, "90", "1");
    assertThat(replay.compare(2).status()).isEqualTo("MATCH");
    place(BUYER_ACTOR, "later", Side.BUY, "90", "1");
    assertThat(count("matching_replay_cases")).isEqualTo(3);
    assertThat(count("ledger_entries")).isGreaterThanOrEqualTo(ledger);
    long after = count("ledger_entries");
    long afterOutbox = count("outbox");
    replay.compare(2);
    assertThat(count("ledger_entries")).isEqualTo(after);
    assertThat(count("outbox")).isEqualTo(afterOutbox);
    assertLedgerAndReservations();
  }

  @Test
  void checksumDamageStopsAndChangedExpectedPlanReportsMismatch() {
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    sql.update("UPDATE exchange.matching_replay_cases SET checksum='damaged'");
    assertThatThrownBy(() -> replay.compare(1)).hasMessage("MATCHING_REPLAY_CHECKSUM_MISMATCH");
    sql.update(
        "UPDATE exchange.matching_replay_cases SET"
            + " body=replace(body,'\"selfTradePrevented\":false','\"selfTradePrevented\":true')");
    sql.update(
        "UPDATE exchange.matching_replay_cases SET"
            + " checksum=encode(sha256(convert_to(body,'UTF8')),'hex')");
    assertThat(replay.compare(1).status()).isEqualTo("MISMATCH");
    assertThat(replay.compareRange(1, 1).status()).isEqualTo("MISMATCH");
    assertThat(replay.compareChain(1, 1).status()).isEqualTo("MISMATCH");
    assertThatThrownBy(() -> replay.compare(99)).hasMessage("MATCHING_REPLAY_NOT_FOUND");
  }

  @Test
  void recordingFailureRollsBackOrderAndLedger() {
    sql.execute(
        "ALTER TABLE exchange.matching_replay_cases ADD CONSTRAINT test_record_failure"
            + " CHECK(false)");
    try {
      assertThatThrownBy(() -> place(BUYER_ACTOR, "fail", Side.BUY, "100", "1"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(count("orders")).isZero();
      assertThat(count("commands")).isZero();
      assertThat(count("ledger_entries")).isZero();
    } finally {
      sql.execute("ALTER TABLE exchange.matching_replay_cases DROP CONSTRAINT test_record_failure");
    }
  }

  private class EngineResource implements AutoCloseable {
    final TradingEngine engine = new TradingEngine(service, dataSource, 16, false);

    EngineResource() {
      engine.start();
    }

    public void close() {
      engine.stop();
    }
  }

  @Test
  void savedRulesReproduceSelfTradePrevention() {
    place(SELLER_ACTOR, "sell", Side.SELL, "100", "2");
    place(BUYER_ACTOR, "fund-seller", Side.BUY, "100", "1");
    place(SELLER_ACTOR, "self", Side.BUY, "100", "0.1");
    var result = replay.compare(3);
    assertThat(result.status()).isEqualTo("MATCH");
    assertThat(result.selfTradePrevented()).isTrue();
    assertThat(replay.compareChain(1, 3).status()).isEqualTo("MATCH");
    assertThat(result.trades()).isZero();
  }
}
