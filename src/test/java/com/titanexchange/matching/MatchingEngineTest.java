package com.titanexchange.matching;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatchingEngineTest {
  private static final UUID MARKET = id("BTC-USD");
  private final MatchingEngine engine = new MatchingEngine();
  private final MarketRules rules = rules("0", "0.01");

  @Test
  void emptyBookLeavesNewOrderOpen() {
    LimitOrder incoming = order("buyer", Side.BUY, "100", "1", 1);
    MatchPlan plan = match(incoming);
    assertThat(plan.trades()).isEmpty();
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.OPEN);
    assertQuantity(plan.incomingOrder(), "0", "0", "1");
  }

  @Test
  void buyChoosesLowestPriceThenEarliestSequence() {
    LimitOrder early = order("seller-a", Side.SELL, "90.00", "0.75", 1);
    LimitOrder expensive = order("seller-b", Side.SELL, "95", "1", 2);
    LimitOrder late = order("seller-c", Side.SELL, "90", "0.50", 3);
    LimitOrder incoming = order("buyer", Side.BUY, "100", "2", 4);

    MatchPlan plan = match(incoming, expensive, late, early);

    assertThat(plan.trades())
        .extracting(MatchPlan.Trade::makerOrderId)
        .containsExactly(early.id(), late.id(), expensive.id());
    assertThat(plan.trades()).extracting(MatchPlan.Trade::matchIndex).containsExactly(1, 2, 3);
    assertThat(plan.trades().getFirst().price()).isEqualByComparingTo("90");
    assertThat(plan.trades().getLast().quantity()).isEqualByComparingTo("0.75");
    assertThat(plan.makerOrders().getLast().remainingQuantity()).isEqualByComparingTo("0.25");
    assertQuantity(plan.incomingOrder(), "2", "0", "0");
  }

  @Test
  void sellChoosesHighestPriceAndUsesExistingBuyPrice() {
    LimitOrder lower = order("buyer-a", Side.BUY, "105", "0.60", 1);
    LimitOrder higher = order("buyer-b", Side.BUY, "110", "0.50", 2);
    LimitOrder incoming = order("seller", Side.SELL, "100", "1", 3);

    MatchPlan plan = match(incoming, lower, higher);

    assertThat(plan.trades())
        .extracting(MatchPlan.Trade::makerOrderId)
        .containsExactly(higher.id(), lower.id());
    MatchPlan.Trade first = plan.trades().getFirst();
    assertThat(first.price()).isEqualByComparingTo("110");
    assertThat(first.buyerOrderId()).isEqualTo(higher.id());
    assertThat(first.sellerOrderId()).isEqualTo(incoming.id());
    assertThat(first.makerSide()).isEqualTo(Side.BUY);
    assertQuantity(plan.makerOrders().getLast(), "0.50", "0", "0.10");
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void stopsWhenBestOppositePriceDoesNotCross(Side incomingSide) {
    Side makerSide = incomingSide == Side.BUY ? Side.SELL : Side.BUY;
    String makerPrice = incomingSide == Side.BUY ? "101" : "99";
    MatchPlan plan =
        match(
            order("incoming", incomingSide, "100", "1", 2),
            order("maker", makerSide, makerPrice, "1", 1));
    assertThat(plan.trades()).isEmpty();
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.OPEN);
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void equalPriceAndQuantityFillBothOrders(Side incomingSide) {
    Side makerSide = incomingSide == Side.BUY ? Side.SELL : Side.BUY;
    MatchPlan plan =
        match(
            order("incoming", incomingSide, "100", "1", 2),
            order("maker", makerSide, "100", "1", 1));
    assertThat(plan.trades()).hasSize(1);
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.FILLED);
    assertThat(plan.makerOrders().getFirst().status()).isEqualTo(OrderStatus.FILLED);
  }

  @Test
  void partialFillLeavesIncomingRemainderOpen() {
    MatchPlan plan =
        match(order("buyer", Side.BUY, "100", "1", 2), order("seller", Side.SELL, "90", "0.40", 1));
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
    assertQuantity(plan.incomingOrder(), "0.40", "0", "0.60");
    assertThat(plan.trades().getFirst().quoteAmount()).isEqualByComparingTo("36");
  }

  @Test
  void makerResultIncludesEarlierFills() {
    LimitOrder maker = partialOrder("seller", Side.SELL, "90", "1", "0.40", 1);
    MatchPlan plan = match(order("buyer", Side.BUY, "100", "0.10", 2), maker);
    assertQuantity(plan.makerOrders().getFirst(), "0.70", "0", "0.30");
  }

  @Test
  void selfTradeCancelsOnlyIncomingAndDoesNotSkipToNextMaker() {
    LimitOrder own = order("same", Side.SELL, "90", "0.40", 1);
    LimitOrder other = order("other", Side.SELL, "95", "1", 2);
    MatchPlan plan = match(order("same", Side.BUY, "100", "1", 3), own, other);
    assertThat(plan.selfTradePrevented()).isTrue();
    assertThat(plan.trades()).isEmpty();
    assertThat(plan.makerOrders()).isEmpty();
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.CANCELED);
    assertQuantity(plan.incomingOrder(), "0", "1", "0");
    assertThat(own.remainingQuantity()).isEqualByComparingTo("0.40");
  }

  @Test
  void selfTradePreservesEarlierTradesWithOtherAccounts() {
    LimitOrder other = order("other", Side.SELL, "90", "0.40", 1);
    LimitOrder own = order("same", Side.SELL, "95", "0.50", 2);
    MatchPlan plan = match(order("same", Side.BUY, "100", "1", 3), own, other);
    assertThat(plan.trades()).hasSize(1);
    assertThat(plan.trades().getFirst().makerOrderId()).isEqualTo(other.id());
    assertQuantity(plan.incomingOrder(), "0.40", "0.60", "0");
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.CANCELED);
    assertThat(plan.makerOrders())
        .extracting(MatchPlan.OrderResult::orderId)
        .containsExactly(other.id());
  }

  @Test
  void ownOrderBeyondPriceLimitDoesNotCancelIncoming() {
    MatchPlan plan =
        match(order("same", Side.BUY, "100", "1", 2), order("same", Side.SELL, "101", "1", 1));
    assertThat(plan.selfTradePrevented()).isFalse();
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.OPEN);
  }

  @Test
  void feeIsFlooredInQuoteAssetForBothSides() {
    var book =
        new OrderBookSnapshot(
            rules("0.001", "0.01"), List.of(order("seller", Side.SELL, "123", "0.13", 1)));
    MatchPlan plan = engine.plan(order("buyer", Side.BUY, "130", "0.13", 2), book);
    MatchPlan.Trade trade = plan.trades().getFirst();
    assertThat(trade.quoteAmount()).isEqualByComparingTo("15.99");
    assertThat(trade.buyerFee()).isEqualByComparingTo("0.01");
    assertThat(trade.sellerFee()).isEqualByComparingTo("0.01");
  }

  @Test
  void feeIsFlooredForEachTradeNotForTheOrderTotal() {
    var book =
        new OrderBookSnapshot(
            rules("0.001", "0.01"),
            List.of(
                order("seller-a", Side.SELL, "999", "0.01", 1),
                order("seller-b", Side.SELL, "999", "0.01", 2)));
    MatchPlan plan = engine.plan(order("buyer", Side.BUY, "999", "0.02", 3), book);
    assertThat(plan.trades()).hasSize(2);
    for (MatchPlan.Trade trade : plan.trades()) {
      assertThat(trade.buyerFee()).isEqualByComparingTo("0");
      assertThat(trade.sellerFee()).isEqualByComparingTo("0");
    }
  }

  @Test
  void remainingMakerAmountMayBeBelowMinimumOrderAmount() {
    var book =
        new OrderBookSnapshot(
            rules("0", "10"), List.of(partialOrder("seller", Side.SELL, "100", "1", "0.01", 1)));
    MatchPlan plan = engine.plan(order("buyer", Side.BUY, "100", "1", 2), book);
    assertThat(plan.trades().getFirst().quoteAmount()).isEqualByComparingTo("1");
  }

  @Test
  void calculationDoesNotMutateInputsAndIsRepeatable() {
    LimitOrder maker = order("seller", Side.SELL, "90", "1", 1);
    List<LimitOrder> orders = new ArrayList<>(List.of(maker));
    var book = new OrderBookSnapshot(rules, orders);
    orders.clear();
    LimitOrder incoming = order("buyer", Side.BUY, "100", "0.20", 2);
    MatchPlan first = engine.plan(incoming, book);
    assertThat(engine.plan(incoming, book)).isEqualTo(first);
    assertThat(maker.remainingQuantity()).isEqualByComparingTo("1");
    assertThat(incoming.remainingQuantity()).isEqualByComparingTo("0.20");
    assertThatExceptionOfType(UnsupportedOperationException.class)
        .isThrownBy(() -> first.trades().clear());
    assertThatExceptionOfType(UnsupportedOperationException.class)
        .isThrownBy(() -> book.oppositeOrders(Side.BUY).clear());
  }

  @Test
  void rejectsWrongTickStepMinimumMaximumAndDecimalPrecision() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(order("a", Side.BUY, "100.50", "1", 1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(order("a", Side.BUY, "100", "0.001", 1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(order("a", Side.BUY, "100", "1000001", 1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(order("a", Side.BUY, "100000001", "1", 1)));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                engine.plan(
                    order("a", Side.BUY, "1", "0.01", 1),
                    new OrderBookSnapshot(rules("0", "10"), List.of())));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order("a", Side.BUY, "0.0000000000000000001", "1", 1));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order("a", Side.BUY, "100000000000000000000", "1", 1));
    assertThatIllegalArgumentException().isThrownBy(() -> order("a", Side.BUY, "0", "1", 1));
    assertThatIllegalArgumentException().isThrownBy(() -> order("a", Side.BUY, "100", "-1", 1));
  }

  @Test
  void rejectsCorruptBookAndPreviouslyProcessedIncomingOrder() {
    LimitOrder maker = order("maker", Side.SELL, "90", "1", 1);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new OrderBookSnapshot(rules, List.of(maker, maker)));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new OrderBookSnapshot(
                    rules, List.of(maker, order("buyer", Side.BUY, "90", "1", 2))));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(partialOrder("a", Side.BUY, "100", "1", "0.50", 2), maker));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(order("a", Side.BUY, "100", "1", 1), maker));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> engine.plan(maker, new OrderBookSnapshot(rules, List.of(maker))));
  }

  @Test
  void rejectsWrongMarketAndRuleVersion() {
    LimitOrder wrongMarket =
        new LimitOrder(
            id("incoming"),
            id("buyer"),
            id("other-market"),
            1,
            Side.BUY,
            n("100"),
            n("1"),
            n("1"),
            2);
    LimitOrder wrongVersion =
        new LimitOrder(
            id("incoming"), id("buyer"), MARKET, 2, Side.BUY, n("100"), n("1"), n("1"), 2);
    assertThatIllegalArgumentException().isThrownBy(() -> match(wrongMarket));
    assertThatIllegalArgumentException().isThrownBy(() -> match(wrongVersion));
  }

  @Test
  void rejectsRuleThatWouldRequireRoundingTradeAmount() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new MarketRules(
                    MARKET, 1, 2, 2, n("0.01"), n("0.01"), n("0.01"), n("100"), n("10"), n("0")));
    assertThatIllegalArgumentException().isThrownBy(() -> rules("1", "0.01"));
    assertThatIllegalArgumentException().isThrownBy(() -> rules("-0.01", "0.01"));
  }

  @Test
  void seededExamplesConserveQuantityAndRespectLimitPrice() {
    Random random = new Random(42);
    for (int example = 0; example < 200; example++) {
      List<LimitOrder> makers = new ArrayList<>();
      for (int i = 1; i <= 20; i++) {
        makers.add(
            order(
                "seller-" + i,
                Side.SELL,
                Integer.toString(90 + random.nextInt(21)),
                Integer.toString(1 + random.nextInt(5)),
                i));
      }
      LimitOrder incoming =
          order("buyer", Side.BUY, "100", Integer.toString(1 + random.nextInt(50)), 21);
      MatchPlan plan = engine.plan(incoming, new OrderBookSnapshot(rules, makers));
      BigDecimal totalTraded = BigDecimal.ZERO;
      for (MatchPlan.Trade trade : plan.trades()) {
        totalTraded = totalTraded.add(trade.quantity());
        assertThat(trade.price()).isLessThanOrEqualTo(incoming.price());
        assertThat(trade.quantity()).isPositive();
        assertThat(trade.quoteAmount())
            .isEqualByComparingTo(trade.price().multiply(trade.quantity()));
        LimitOrder maker = null;
        for (LimitOrder candidate : makers) {
          if (candidate.id().equals(trade.makerOrderId())) maker = candidate;
        }
        assertThat(maker).isNotNull();
        assertThat(trade.quantity()).isLessThanOrEqualTo(maker.remainingQuantity());
      }
      assertThat(totalTraded.add(plan.incomingOrder().remainingQuantity()))
          .isEqualByComparingTo(incoming.originalQuantity());
      assertThat(plan.incomingOrder().filledQuantity()).isEqualByComparingTo(totalTraded);
    }
  }

  @Test
  void equalBuyPricesUseEarlierSequenceWhenNewOrderIsSell() {
    LimitOrder early = order("buyer-a", Side.BUY, "100", "1", 1);
    LimitOrder late = order("buyer-b", Side.BUY, "100.00", "1", 2);
    MatchPlan plan = match(order("seller", Side.SELL, "95", "1", 3), late, early);
    assertThat(plan.trades()).extracting(MatchPlan.Trade::makerOrderId).containsExactly(early.id());
  }

  @Test
  void fullFillStopsBeforeLaterSelfOrder() {
    LimitOrder other = order("other", Side.SELL, "90", "1", 1);
    LimitOrder own = order("same", Side.SELL, "95", "1", 2);
    MatchPlan plan = match(order("same", Side.BUY, "100", "1", 3), other, own);
    assertThat(plan.selfTradePrevented()).isFalse();
    assertThat(plan.incomingOrder().status()).isEqualTo(OrderStatus.FILLED);
    assertThat(plan.trades()).hasSize(1);
  }

  @Test
  void multiplicationOverflowIsRejectedBeforePlanning() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> match(order("buyer", Side.BUY, "99999999999999999999", "2", 1)))
        .withMessageContaining("DB");
  }

  private MatchPlan match(LimitOrder incoming, LimitOrder... makers) {
    return engine.plan(incoming, new OrderBookSnapshot(rules, List.of(makers)));
  }

  private static MarketRules rules(String feeRate, String minimum) {
    return new MarketRules(
        MARKET, 1, 2, 2, n("1"), n("0.01"), n(minimum), n("100000000"), n("1000000"), n(feeRate));
  }

  private static LimitOrder order(
      String account, Side side, String price, String quantity, long sequence) {
    return partialOrder(account, side, price, quantity, quantity, sequence);
  }

  private static LimitOrder partialOrder(
      String account, Side side, String price, String original, String remaining, long sequence) {
    return new LimitOrder(
        id("order-" + sequence),
        id(account),
        MARKET,
        1,
        side,
        n(price),
        n(original),
        n(remaining),
        sequence);
  }

  private static void assertQuantity(
      MatchPlan.OrderResult result, String filled, String canceled, String remaining) {
    assertThat(result.filledQuantity()).isEqualByComparingTo(filled);
    assertThat(result.canceledQuantity()).isEqualByComparingTo(canceled);
    assertThat(result.remainingQuantity()).isEqualByComparingTo(remaining);
  }

  private static BigDecimal n(String value) {
    return new BigDecimal(value);
  }

  private static UUID id(String value) {
    return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
  }
}
