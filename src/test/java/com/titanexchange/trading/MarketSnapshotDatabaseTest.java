package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.market.MarketSnapshotService;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MarketSnapshotDatabaseTest extends TradingDatabaseSupport {
  @Autowired MarketSnapshotService snapshots;

  @Test
  void snapshotShowsOnlyRemainingBookAndCommittedTrade() throws Exception {
    var buy = place(BUYER_ACTOR, "screen-buy", Side.BUY, "100", "1");
    place(SELLER_ACTOR, "screen-sell", Side.SELL, "100", "0.4");
    var snapshot = snapshots.read("TBASE-TQUOTE");
    assertThat(snapshot.bids()).hasSize(1);
    assertThat(new BigDecimal(snapshot.bids().getFirst().quantity())).isEqualByComparingTo("0.6");
    assertThat(snapshot.asks()).isEmpty();
    assertThat(snapshot.trades()).hasSize(1);
    assertThat(new BigDecimal(snapshot.trades().getFirst().quantity())).isEqualByComparingTo("0.4");
    var engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
    try {
      engine
          .submit(new CancelOrder(BUYER_ACTOR, "screen-cancel", buy.orderId()))
          .await(java.time.Duration.ofSeconds(5));
    } finally {
      engine.stop();
    }
    assertThat(snapshots.read("TBASE-TQUOTE").bids()).isEmpty();
  }
}
