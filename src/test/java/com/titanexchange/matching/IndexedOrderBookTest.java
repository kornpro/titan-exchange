package com.titanexchange.matching;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class IndexedOrderBookTest {
  private final UUID market = new UUID(0, 1);
  private final MarketRules rules =
      new MarketRules(
          market, 1, 2, 2, n("1"), n("0.01"), n("0.01"), n("100000"), n("1000"), n("0"));

  @Test
  void indexesPricesAndPriorityWithoutInputOrderDependence() {
    IndexedOrderBook book = new IndexedOrderBook(rules);
    LimitOrder late = order(3, Side.SELL, "90", "1");
    LimitOrder early = order(1, Side.SELL, "90.00", "1");
    LimitOrder expensive = order(2, Side.SELL, "95", "1");
    book.restore(late);
    book.restore(expensive);
    book.restore(early);
    assertThat(book.oppositeOrders(Side.BUY)).containsExactly(early, late, expensive);
    assertThat(book.get(late.id())).isSameAs(late);
  }

  @Test
  void applyingCommittedPlanKeepsOnlyRemainingOrdersAndRejectsReapply() {
    IndexedOrderBook book = new IndexedOrderBook(rules);
    LimitOrder seller = order(1, Side.SELL, "90", "0.4");
    book.restore(seller);
    LimitOrder buyer = order(2, Side.BUY, "100", "1");
    MatchPlan plan = new MatchingEngine().plan(buyer, book);
    assertThat(book.get(seller.id()).remainingQuantity()).isEqualByComparingTo("0.4");
    book.apply(buyer, plan);
    assertThat(book.get(seller.id())).isNull();
    assertThat(book.get(buyer.id()).remainingQuantity()).isEqualByComparingTo("0.6");
    assertThat(book.size()).isEqualTo(1);
    assertThatIllegalStateException().isThrownBy(() -> book.apply(buyer, plan));
  }

  @Test
  void fullyFilledOrdersLeaveNoPriceLevelsAndCannotBeAppliedTwice() {
    IndexedOrderBook book = new IndexedOrderBook(rules);
    book.restore(order(1, Side.SELL, "90", "1"));
    LimitOrder incoming = order(2, Side.BUY, "100", "1");
    MatchPlan plan = new MatchingEngine().plan(incoming, book);
    book.apply(incoming, plan);
    assertThat(book.size()).isZero();
    assertThat(book.oppositeOrders(Side.BUY)).isEmpty();
    assertThat(book.oppositeOrders(Side.SELL)).isEmpty();
    assertThatIllegalStateException().isThrownBy(() -> book.apply(incoming, plan));
  }

  @Test
  void indexedAndSnapshotCalculationAgreeForSeededBooks() {
    Random random = new Random(73);
    for (int sample = 0; sample < 100; sample++) {
      IndexedOrderBook indexed = new IndexedOrderBook(rules);
      List<LimitOrder> orders = new ArrayList<>();
      for (int i = 1; i <= 30; i++) {
        LimitOrder maker = order(i, Side.SELL, Integer.toString(90 + random.nextInt(20)), "1");
        orders.add(maker);
        indexed.restore(maker);
      }
      LimitOrder incoming = order(31, Side.BUY, "100", Integer.toString(1 + random.nextInt(20)));
      var matching = new MatchingEngine();
      assertThat(matching.plan(incoming, indexed))
          .isEqualTo(matching.plan(incoming, new OrderBookSnapshot(rules, orders)));
    }
  }

  private LimitOrder order(long seq, Side side, String price, String quantity) {
    return new LimitOrder(
        new UUID(0, seq),
        new UUID(1, seq),
        market,
        1,
        side,
        n(price),
        n(quantity),
        n(quantity),
        seq);
  }

  private static BigDecimal n(String number) {
    return new BigDecimal(number);
  }
}
