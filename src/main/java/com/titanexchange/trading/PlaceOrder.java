package com.titanexchange.trading;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** actorId는 인증 어댑터가 정합니다. HTTP 본문에서 신뢰하지 않습니다. */
public record PlaceOrder(
    UUID actorId, String requestId, UUID marketId, Side side, BigDecimal price, BigDecimal quantity)
    implements TradingRequest {
  public PlaceOrder {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(marketId);
    Objects.requireNonNull(side);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128) {
      throw new IllegalArgumentException("requestId는 1~128자여야 합니다.");
    }
    if (price == null || quantity == null || price.signum() <= 0 || quantity.signum() <= 0) {
      throw new IllegalArgumentException("가격과 수량은 양수여야 합니다.");
    }
    // 비정상적인 숫자가 해시 정규화 중 과도하게 커지지 않도록 입구에서 제한합니다.
    if (price.precision() > 100
        || Math.abs((long) price.scale()) > 100
        || quantity.precision() > 100
        || Math.abs((long) quantity.scale()) > 100) {
      throw new IllegalArgumentException("가격 또는 수량의 표현 범위를 초과했습니다.");
    }
  }
}
