package com.titanexchange.matching;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** 저장 전 계산 결과. 자산 예약·정산과 DB 커밋은 별도 단계에서 수행합니다. */
public record MatchPlan(
    UUID marketId,
    int ruleVersion,
    OrderResult incomingOrder,
    List<OrderResult> makerOrders,
    List<Trade> trades,
    boolean selfTradePrevented) {

  public MatchPlan {
    makerOrders = List.copyOf(makerOrders);
    trades = List.copyOf(trades);
  }

  /** 수량은 이번 체결량이 아닌 주문 생성 이후의 누적 수량입니다. */
  public record OrderResult(
      UUID orderId,
      BigDecimal filledQuantity,
      BigDecimal canceledQuantity,
      BigDecimal remainingQuantity,
      OrderStatus status) {}

  /** matchIndex는 이번 신규 주문에서 1부터 시작하는 체결 순서입니다. */
  public record Trade(
      int matchIndex,
      UUID makerOrderId,
      UUID takerOrderId,
      UUID buyerOrderId,
      UUID sellerOrderId,
      Side makerSide,
      BigDecimal price,
      BigDecimal quantity,
      BigDecimal quoteAmount,
      BigDecimal buyerFee,
      BigDecimal sellerFee) {}
}
