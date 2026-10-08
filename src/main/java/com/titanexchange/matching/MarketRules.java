package com.titanexchange.matching;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.UUID;

/** 하나의 시장에서 적용하는 고정된 규칙 버전입니다. */
public record MarketRules(
    UUID marketId,
    int version,
    int baseDecimalPlaces,
    int quoteDecimalPlaces,
    BigDecimal priceTick,
    BigDecimal quantityStep,
    BigDecimal minOrderAmount,
    BigDecimal maxOrderAmount,
    BigDecimal maxOrderQuantity,
    BigDecimal feeRate) {

  public MarketRules {
    Objects.requireNonNull(marketId, "시장 ID가 필요합니다.");
    if (version < 1) {
      throw new IllegalArgumentException("규칙 버전은 양수여야 합니다.");
    }
    if (baseDecimalPlaces < 0
        || baseDecimalPlaces > 18
        || quoteDecimalPlaces < 0
        || quoteDecimalPlaces > 18) {
      throw new IllegalArgumentException("자산 소수 자릿수는 0~18이어야 합니다.");
    }
    DecimalValues.requirePositive("가격 단위", priceTick);
    DecimalValues.requirePositive("수량 단위", quantityStep);
    DecimalValues.requirePositive("최소 주문 대금", minOrderAmount);
    DecimalValues.requirePositive("최대 주문 대금", maxOrderAmount);
    DecimalValues.requirePositive("최대 주문 수량", maxOrderQuantity);
    DecimalValues.requireStorable("수수료율", feeRate);
    if (feeRate.signum() < 0 || feeRate.compareTo(BigDecimal.ONE) >= 0) {
      throw new IllegalArgumentException("수수료율은 0 이상 1 미만이어야 합니다.");
    }
    if (minOrderAmount.compareTo(maxOrderAmount) > 0
        || quantityStep.compareTo(maxOrderQuantity) > 0) {
      throw new IllegalArgumentException("최소 단위/한도가 최대 한도를 초과했습니다.");
    }
    DecimalValues.requireScale("수량 단위", quantityStep, baseDecimalPlaces);
    DecimalValues.requireScale("최소 주문 대금", minOrderAmount, quoteDecimalPlaces);
    DecimalValues.requireScale("최대 주문 대금", maxOrderAmount, quoteDecimalPlaces);
    DecimalValues.requireScale("최대 주문 수량", maxOrderQuantity, baseDecimalPlaces);
    // 모든 유효한 가격×수량이 결제 자산 단위에 맞아야 대금을 임의 반올림하지 않습니다.
    BigDecimal smallestTradeAmount = priceTick.multiply(quantityStep);
    DecimalValues.requireStorable("최소 체결 대금", smallestTradeAmount);
    DecimalValues.requireScale("최소 체결 대금", smallestTradeAmount, quoteDecimalPlaces);
  }

  public void validateOrder(LimitOrder order) {
    if (!marketId.equals(order.marketId()) || version != order.ruleVersion()) {
      throw new IllegalArgumentException("주문의 시장 또는 규칙 버전이 다릅니다.");
    }
    DecimalValues.requireMultiple("가격", order.price(), priceTick);
    DecimalValues.requireMultiple("원래 수량", order.originalQuantity(), quantityStep);
    DecimalValues.requireMultiple("남은 수량", order.remainingQuantity(), quantityStep);
    DecimalValues.requireScale("원래 수량", order.originalQuantity(), baseDecimalPlaces);
    if (order.originalQuantity().compareTo(maxOrderQuantity) > 0) {
      throw new IllegalArgumentException("최대 주문 수량을 초과했습니다.");
    }
    BigDecimal originalAmount = order.price().multiply(order.originalQuantity());
    DecimalValues.requireStorable("주문 대금", originalAmount);
    if (originalAmount.compareTo(minOrderAmount) < 0
        || originalAmount.compareTo(maxOrderAmount) > 0) {
      throw new IllegalArgumentException("주문 대금이 최소/최대 한도를 벗어났습니다.");
    }
    // 이미 부분 체결된 주문의 남은 대금에는 최소 주문 한도를 다시 적용하지 않습니다.
  }

  public BigDecimal calculateFee(BigDecimal quoteAmount) {
    DecimalValues.requirePositive("체결 대금", quoteAmount);
    DecimalValues.requireScale("체결 대금", quoteAmount, quoteDecimalPlaces);
    return quoteAmount.multiply(feeRate).setScale(quoteDecimalPlaces, RoundingMode.DOWN);
  }
}
