package com.titanexchange.matching;

import java.math.BigDecimal;

/** 주문에 묶어 둘 금액/수량입니다. 매수는 대금과 수수료, 매도는 자산 수량입니다. */
public final class OrderReservation {
  private OrderReservation() {}

  public static BigDecimal required(LimitOrder order, BigDecimal remaining, MarketRules rules) {
    if (remaining.signum() == 0) return BigDecimal.ZERO;
    if (order.side() == Side.SELL) return remaining;
    BigDecimal amount = order.price().multiply(remaining);
    return amount.add(rules.calculateFee(amount));
  }
}
