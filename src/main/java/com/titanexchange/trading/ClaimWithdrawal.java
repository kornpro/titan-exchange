package com.titanexchange.trading;

import java.util.*;

/** 외부 호출 전에 시도 번호와 소유권을 확정합니다. */
public record ClaimWithdrawal(UUID actorId, String requestId, UUID withdrawalId, UUID attemptId)
    implements TradingRequest {
  public ClaimWithdrawal {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(withdrawalId);
    Objects.requireNonNull(attemptId);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 키 오류");
  }
}
