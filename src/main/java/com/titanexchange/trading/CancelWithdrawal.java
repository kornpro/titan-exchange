package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

public record CancelWithdrawal(UUID actorId, String requestId, UUID withdrawalId)
    implements TradingRequest {
  public CancelWithdrawal {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(withdrawalId);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 키 오류");
  }
}
