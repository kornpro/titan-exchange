package com.titanexchange.matching;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** 신규 주문 또는 주문장에 남아 있는 주문. 취소·완료 주문은 주문장에 넣지 않습니다. */
public record LimitOrder(
    UUID id,
    UUID accountId,
    UUID marketId,
    int ruleVersion,
    Side side,
    BigDecimal price,
    BigDecimal originalQuantity,
    BigDecimal remainingQuantity,
    long prioritySequence) {

  public LimitOrder {
    Objects.requireNonNull(id, "주문 ID가 필요합니다.");
    Objects.requireNonNull(accountId, "계정 ID가 필요합니다.");
    Objects.requireNonNull(marketId, "시장 ID가 필요합니다.");
    Objects.requireNonNull(side, "매수/매도 구분이 필요합니다.");
    if (ruleVersion < 1 || prioritySequence < 1) {
      throw new IllegalArgumentException("규칙 버전과 접수 순번은 양수여야 합니다.");
    }
    DecimalValues.requirePositive("가격", price);
    DecimalValues.requirePositive("원래 수량", originalQuantity);
    DecimalValues.requirePositive("남은 수량", remainingQuantity);
    if (remainingQuantity.compareTo(originalQuantity) > 0) {
      throw new IllegalArgumentException("남은 수량이 원래 수량보다 클 수 없습니다.");
    }
  }
}
