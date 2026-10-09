package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.api.*;
import com.titanexchange.matching.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CustomerHistoryDatabaseTest extends TradingDatabaseSupport {
  @Autowired CustomerHistoryService history;
  final Instant from = Instant.parse("2026-10-01T00:00:00Z");
  final Instant to = Instant.parse("2026-11-01T00:00:00Z");

  @Test
  void equalTimestampsPageWithoutDuplicatesAndExcludeOtherCustomer() {
    for (int i = 0; i < 5; i++) place(BUYER_ACTOR, "buy-" + i, Side.BUY, "100", "1");
    place(SELLER_ACTOR, "sell", Side.SELL, "200", "1");
    sql.update(
        "UPDATE exchange.orders SET created_at=?", java.sql.Timestamp.from(from.plusSeconds(1)));
    List<String> expected =
        sql.queryForList(
            "SELECT id::text FROM exchange.orders WHERE account_id=? ORDER BY created_at DESC,id"
                + " DESC",
            String.class,
            BUYER);
    List<String> found = new ArrayList<>();
    String cursor = null;
    do {
      var page = history.orders(BUYER_ACTOR, from, to, null, null, null, 2, cursor);
      found.addAll(page.items().stream().map(OrderDetail::orderId).toList());
      cursor = page.nextCursor();
      assertThat(page.hasNext()).isEqualTo(cursor != null);
    } while (cursor != null);
    assertThat(found).containsExactlyElementsOf(expected);
    assertThat(history.orders(SELLER_ACTOR, from, to, null, null, null, 50, null).items())
        .hasSize(1);
  }

  @Test
  void orderFiltersAndHalfOpenTimeBoundsAreApplied() {
    place(BUYER_ACTOR, "included", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "excluded", Side.BUY, "100", "1");
    sql.update(
        "UPDATE exchange.orders SET created_at=? WHERE id=(SELECT id FROM exchange.orders ORDER BY"
            + " priority_sequence LIMIT 1)",
        java.sql.Timestamp.from(from));
    sql.update(
        "UPDATE exchange.orders SET created_at=? WHERE id=(SELECT id FROM exchange.orders ORDER BY"
            + " priority_sequence DESC LIMIT 1)",
        java.sql.Timestamp.from(to));
    assertThat(
            history
                .orders(BUYER_ACTOR, from, to, "TBASE-TQUOTE", Side.BUY, OrderStatus.OPEN, 50, null)
                .items())
        .hasSize(1);
    assertThat(history.orders(BUYER_ACTOR, from, to, null, Side.SELL, null, 50, null).items())
        .isEmpty();
    assertThat(
            history.orders(BUYER_ACTOR, from, to, null, null, OrderStatus.FILLED, 50, null).items())
        .isEmpty();
    assertThat(
            history.orders(BUYER_ACTOR, from, to, "UNKNOWN-MARKET", null, null, 50, null).items())
        .isEmpty();
    sql.update("UPDATE exchange.principals SET enabled=false WHERE id=?", BUYER_ACTOR);
    assertThat(history.orders(BUYER_ACTOR, from, to, null, null, null, 50, null).items()).isEmpty();
  }

  @Test
  void tradesWithSameTimestampPageAndReturnOnlyOwnSideOrderAndFee() {
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.01");
    List<String> sellers = new ArrayList<>();
    for (int i = 0; i < 3; i++)
      sellers.add(place(SELLER_ACTOR, "sell-" + i, Side.SELL, "100", "1").orderId().toString());
    String buyer = place(BUYER_ACTOR, "buy", Side.BUY, "100", "3").orderId().toString();
    Instant time =
        sql.queryForObject("SELECT min(recorded_at) FROM exchange.trades", java.sql.Timestamp.class)
            .toInstant();
    Instant start = time.minusSeconds(1), end = time.plusSeconds(1);
    List<String> found = new ArrayList<>();
    String cursor = null;
    do {
      var page = history.trades(BUYER_ACTOR, start, end, "TBASE-TQUOTE", Side.BUY, 1, cursor);
      for (var trade : page.items()) {
        assertThat(trade.orderId()).isEqualTo(buyer);
        assertThat(trade.side()).isEqualTo("BUY");
        assertThat(new java.math.BigDecimal(trade.fee())).isEqualByComparingTo("1");
        found.add(trade.tradeId());
      }
      cursor = page.nextCursor();
    } while (cursor != null);
    assertThat(found).hasSize(3).doesNotHaveDuplicates();
    assertThat(found)
        .containsExactlyElementsOf(
            sql.queryForList(
                "SELECT id::text FROM exchange.trades ORDER BY recorded_at DESC,id DESC",
                String.class));
    var sellerPage = history.trades(SELLER_ACTOR, start, end, null, null, 50, null);
    assertThat(sellerPage.items())
        .extracting(TradeDetail::orderId)
        .containsExactlyInAnyOrderElementsOf(sellers);
    assertThat(sellerPage.items()).extracting(TradeDetail::side).containsOnly("SELL");
    assertThat(history.trades(BUYER_ACTOR, start, end, null, Side.SELL, 50, null).items())
        .isEmpty();
    assertThat(history.trades(BUYER_ACTOR, start, time, null, null, 50, null).items()).isEmpty();
    assertThat(history.trades(BUYER_ACTOR, time, end, null, null, 50, null).items()).hasSize(3);
    assertThat(history.trades(uuid(999), start, end, null, null, 50, null).items()).isEmpty();
  }

  @Test
  void newerInsertBetweenPagesDoesNotShiftOlderRows() {
    for (int i = 0; i < 3; i++) place(BUYER_ACTOR, "buy-" + i, Side.BUY, "100", "1");
    sql.update(
        "UPDATE exchange.orders SET created_at=?", java.sql.Timestamp.from(from.plusSeconds(1)));
    var first = history.orders(BUYER_ACTOR, from, to, null, null, null, 2, null);
    var newOrder = place(BUYER_ACTOR, "new", Side.BUY, "100", "1");
    sql.update(
        "UPDATE exchange.orders SET created_at=? WHERE id=?",
        java.sql.Timestamp.from(from.plusSeconds(2)),
        newOrder.orderId());
    var second = history.orders(BUYER_ACTOR, from, to, null, null, null, 2, first.nextCursor());
    assertThat(second.items()).hasSize(1);
    assertThat(second.items().getFirst().orderId())
        .isNotIn(first.items().stream().map(OrderDetail::orderId).toList());
    assertThat(second.hasNext()).isFalse();
    assertThat(second.nextCursor()).isNull();
  }
}
