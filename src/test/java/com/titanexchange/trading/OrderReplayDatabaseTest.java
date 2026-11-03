package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.replay.OrderReplayService;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@org.springframework.boot.test.context.SpringBootTest(
    properties = "titan.trading.initialize-replay-snapshot=true")
class OrderReplayDatabaseTest extends TradingDatabaseSupport {
  @Autowired OrderReplayService replay;

  @Test
  void engineStartCreatesBaselineAndRestartKeepsIt() {
    try (var engine = new EngineResource()) {
      assertThat(replay.compare().status()).isEqualTo("MATCH");
    }
    assertThat(count("order_replay_snapshot")).isEqualTo(1);
    try (var engine = new EngineResource()) {
      assertThat(replay.compare().snapshotSequence()).isZero();
    }
  }

  @Test
  void snapshotAndChangesReplayPartialFillCancelAndDuplicateWithoutWritingMoney() throws Exception {
    assertThat(replay.compare().status()).isEqualTo("NOT_INITIALIZED");
    OrderOutcome sell = place(SELLER_ACTOR, "sell", Side.SELL, "100", "2");
    assertThat(count("order_replay_journal")).isZero();
    replay.initialize();
    long baseline = replay.compare().snapshotSequence();
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "0.5");
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "0.5");
    assertThat(replay.compare().status()).isEqualTo("MATCH");
    try (var engine = new EngineResource()) {
      engine
          .engine
          .submit(new CancelOrder(SELLER_ACTOR, "cancel", sell.orderId()))
          .await(Duration.ofSeconds(10));
    }
    long entries = count("ledger_entries");
    long outbox = count("outbox");
    var result = replay.compare();
    assertThat(result.status()).isEqualTo("MATCH");
    assertThat(result.replayedCommands()).isEqualTo(2);
    assertThat(result.replayedOrders()).isZero();
    replay.initialize();
    assertThat(replay.compare().snapshotSequence()).isEqualTo(baseline);
    assertThat(count("ledger_entries")).isEqualTo(entries);
    assertThat(count("outbox")).isEqualTo(outbox);
    assertLedgerAndReservations();
  }

  @Test
  void emptyChangesStillPreserveSequenceAcrossJournalPages() {
    replay.initialize();
    for (int i = 0; i < 101; i++) {
      place(BUYER_ACTOR, "rejected-" + i, Side.BUY, "100", "20");
    }
    var result = replay.compare();
    assertThat(result.status()).isEqualTo("MATCH");
    assertThat(result.replayedCommands()).isEqualTo(101);
    assertThat(result.replayedOrders()).isZero();
    assertLedgerAndReservations();
  }

  @Test
  void corruptionMissingRecordAndDatabaseMismatchAreNotReportedAsMatch() {
    replay.initialize();
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThat(replay.compare().status()).isEqualTo("MATCH");
    sql.update("UPDATE exchange.orders SET limit_price=101 WHERE status='OPEN'");
    assertThat(replay.compare().status()).isEqualTo("MISMATCH");
    sql.update("UPDATE exchange.order_replay_journal SET body='[]'");
    assertThatThrownBy(replay::compare).hasMessage("REPLAY_CHECKSUM_MISMATCH");
    sql.update("DELETE FROM exchange.order_replay_journal");
    assertThatThrownBy(replay::compare).hasMessage("REPLAY_JOURNAL_GAP");
  }

  @Test
  void journalFailureRollsBackOrderBalanceAndEngineSequence() {
    replay.initialize();
    sql.execute(
        "ALTER TABLE exchange.order_replay_journal ADD CONSTRAINT test_no_journal CHECK(false)");
    try {
      assertThatThrownBy(() -> place(BUYER_ACTOR, "failed", Side.BUY, "100", "1"))
          .isInstanceOf(RuntimeException.class);
      assertThat(count("commands")).isZero();
      assertThat(count("orders")).isZero();
      assertThat(count("ledger_entries")).isZero();
      assertThat(replay.compare().status()).isEqualTo("MATCH");
      assertThat(replay.compare().comparedSequence()).isZero();
      balance(BUYER, "TQUOTE", "1000", "0");
    } finally {
      sql.execute("ALTER TABLE exchange.order_replay_journal DROP CONSTRAINT test_no_journal");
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
}
