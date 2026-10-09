package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

public record CancelOrder(UUID actorId, String requestId, UUID orderId) implements TradingRequest {
  public CancelOrder {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(orderId);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("requestId는 1~128자여야 합니다.");
  }
}
