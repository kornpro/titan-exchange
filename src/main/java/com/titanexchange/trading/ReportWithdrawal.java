package com.titanexchange.trading;

import com.titanexchange.withdrawal.WalletGateway;
import java.util.*;

/** 외부 호출 결과를 기존 거래 큐로 돌려보냅니다. */
public record ReportWithdrawal(
    UUID actorId, String requestId, UUID withdrawalId, UUID attemptId, WalletGateway.Result result)
    implements TradingRequest {
  public ReportWithdrawal {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(withdrawalId);
    Objects.requireNonNull(attemptId);
    Objects.requireNonNull(result);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 키 오류");
  }
}
