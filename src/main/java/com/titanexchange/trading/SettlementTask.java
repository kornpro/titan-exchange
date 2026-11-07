package com.titanexchange.trading;

import com.titanexchange.settlement.SettlementReply;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** 정산 자금도 주문과 동일한 금융 큐에서만 변경합니다. */
public sealed interface SettlementTask extends TradingRequest {
  enum Action {
    APPROVE,
    CANCEL,
    RESUME,
    CHECK
  }

  static void validate(UUID actor, String request) {
    Objects.requireNonNull(actor);
    if (request == null || request.isBlank() || request.length() > 128)
      throw new IllegalArgumentException("요청 번호는 1~128자입니다.");
  }

  record Create(UUID actorId, String requestId, String asset, BigDecimal amount)
      implements SettlementTask {
    public Create {
      validate(actorId, requestId);
      if (asset == null
          || !asset.matches("[A-Z0-9]{2,20}")
          || amount == null
          || amount.signum() <= 0) throw new IllegalArgumentException("정산 자산과 양수 금액이 필요합니다.");
      amount = amount.stripTrailingZeros();
      if (amount.scale() > 18 || amount.precision() - (long) amount.scale() > 20)
        throw new IllegalArgumentException("정산 금액 범위 초과");
    }
  }

  record Decision(
      UUID actorId, String requestId, UUID settlementId, UUID adminId, Action action, String reason)
      implements SettlementTask {
    public Decision {
      validate(actorId, requestId);
      Objects.requireNonNull(settlementId);
      Objects.requireNonNull(action);
      if (reason == null || reason.isBlank() || reason.length() > 300)
        throw new IllegalArgumentException("조치 사유는 1~300자입니다.");
    }
  }

  record Claim(UUID actorId, String requestId, UUID settlementId, UUID owner)
      implements SettlementTask {
    public Claim {
      validate(actorId, requestId);
      Objects.requireNonNull(settlementId);
      Objects.requireNonNull(owner);
    }
  }

  record Report(
      UUID actorId, String requestId, UUID settlementId, UUID owner, SettlementReply reply)
      implements SettlementTask {
    public Report {
      validate(actorId, requestId);
      Objects.requireNonNull(settlementId);
      Objects.requireNonNull(owner);
      Objects.requireNonNull(reply);
    }
  }
}
