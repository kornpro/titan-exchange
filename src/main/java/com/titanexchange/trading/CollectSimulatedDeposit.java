package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

/** 모의 원천의 최신 값을 거래 트랜잭션에서 읽도록 요청합니다. HTTP에 노출하지 않습니다. */
public record CollectSimulatedDeposit(UUID actorId, String requestId, UUID sourceId)
    implements TradingRequest {
  public CollectSimulatedDeposit {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(sourceId);
    if (requestId == null || requestId.isBlank() || requestId.length() > 100)
      throw new IllegalArgumentException("입금 수집 키 오류");
  }
}
