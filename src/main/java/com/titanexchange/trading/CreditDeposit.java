package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

public record CreditDeposit(UUID actorId, String requestId, UUID depositId)
    implements TradingRequest {
  public CreditDeposit {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(depositId);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("입금 요청 키 오류");
  }
}
