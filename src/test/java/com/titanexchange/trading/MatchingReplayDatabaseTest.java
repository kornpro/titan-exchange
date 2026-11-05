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
    assertThat(result.trades()).isZero();
  }
}
