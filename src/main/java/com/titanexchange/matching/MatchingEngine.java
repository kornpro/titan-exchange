package com.titanexchange.matching;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 지정가 GTC 주문의 체결 계획만 계산합니다. Spring, DB, 스레드에 의존하지 않습니다. */
public final class MatchingEngine {

  public MatchPlan plan(LimitOrder incoming, OrderBookSnapshot book) {
    validateNewOrder(incoming, book);

    BigDecimal remainingQuantity = incoming.originalQuantity();
    BigDecimal canceledQuantity = BigDecimal.ZERO;
    boolean selfTradePrevented = false;
    List<MatchPlan.Trade> trades = new ArrayList<>();
    List<MatchPlan.OrderResult> makerResults = new ArrayList<>();

    for (LimitOrder maker : book.oppositeOrders(incoming.side())) {
      if (remainingQuantity.signum() == 0) {
        break;
      }
      if (!pricesCanMatch(incoming, maker)) {
        // 이미 가격순으로 정렬되어 있으므로 뒤의 주문도 체결할 수 없습니다.
        break;
      }
      if (incoming.accountId().equals(maker.accountId())) {
        // 앞서 다른 계정과 체결한 부분은 유지하고 신규 주문의 잔여분만 취소합니다.
        canceledQuantity = remainingQuantity;
        remainingQuantity = BigDecimal.ZERO;
        selfTradePrevented = true;
        break;
      }

      BigDecimal tradeQuantity = remainingQuantity.min(maker.remainingQuantity());
      BigDecimal tradePrice = maker.price();
      BigDecimal quoteAmount = tradePrice.multiply(tradeQuantity);
      BigDecimal fee = book.rules().calculateFee(quoteAmount);
      UUID buyerOrderId = incoming.side() == Side.BUY ? incoming.id() : maker.id();
      UUID sellerOrderId = incoming.side() == Side.SELL ? incoming.id() : maker.id();

      trades.add(
          new MatchPlan.Trade(
              trades.size() + 1,
              maker.id(),
              incoming.id(),
              buyerOrderId,
              sellerOrderId,
              maker.side(),
              tradePrice,
              tradeQuantity,
              quoteAmount,
              fee,
              fee));

      BigDecimal makerRemaining = maker.remainingQuantity().subtract(tradeQuantity);
      makerResults.add(result(maker, makerRemaining, BigDecimal.ZERO));
      remainingQuantity = remainingQuantity.subtract(tradeQuantity);
    }

    return new MatchPlan(
        incoming.marketId(),
        incoming.ruleVersion(),
        result(incoming, remainingQuantity, canceledQuantity),
        makerResults,
        trades,
        selfTradePrevented);
  }

  private void validateNewOrder(LimitOrder incoming, OrderBookSnapshot book) {
    book.rules().validateOrder(incoming);
    if (incoming.remainingQuantity().compareTo(incoming.originalQuantity()) != 0) {
      throw new IllegalArgumentException("신규 주문에 이미 체결된 수량이 있습니다.");
    }
    if (book.containsOrder(incoming.id())) {
      throw new IllegalArgumentException("이미 주문장에 있는 주문입니다.");
    }
    if (incoming.prioritySequence() <= book.latestPrioritySequence()) {
      throw new IllegalArgumentException("신규 주문의 접수 순번이 기존 주문보다 뒤여야 합니다.");
    }
  }

  private boolean pricesCanMatch(LimitOrder incoming, LimitOrder maker) {
    int comparison = incoming.price().compareTo(maker.price());
    if (incoming.side() == Side.BUY) {
      return comparison >= 0;
    }
    return comparison <= 0;
  }

  private MatchPlan.OrderResult result(
      LimitOrder order, BigDecimal remainingQuantity, BigDecimal canceledQuantity) {
    BigDecimal filledQuantity =
        order.originalQuantity().subtract(remainingQuantity).subtract(canceledQuantity);
    OrderStatus status;
    if (canceledQuantity.signum() > 0) {
      status = OrderStatus.CANCELED;
    } else if (remainingQuantity.signum() == 0) {
      status = OrderStatus.FILLED;
    } else if (filledQuantity.signum() > 0) {
      status = OrderStatus.PARTIALLY_FILLED;
    } else {
      status = OrderStatus.OPEN;
    }
    return new MatchPlan.OrderResult(
        order.id(), filledQuantity, canceledQuantity, remainingQuantity, status);
  }
}
