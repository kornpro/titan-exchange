package com.titanexchange.trading;

import com.titanexchange.ramp.RampReply;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** 회사의 요청, 내부 거래, 외부 관찰 모두 같은 금융 엔진에서 순서를 정합니다. */
public sealed interface RampTask extends TradingRequest {
  enum Action {
    ACCEPT,
    CANCEL,
    TRADE,
    RESUME,
    CHECK,
    REFUND
  }

  record Quote(UUID actorId, String requestId, UUID marketId, String direction, BigDecimal amount)
      implements RampTask {
    public Quote {
      SettlementTask.validate(actorId, requestId);
      Objects.requireNonNull(marketId);
      if (direction == null
          || !java.util.Set.of("ON", "OFF").contains(direction)
          || amount == null
          || amount.signum() <= 0) throw new IllegalArgumentException("ON/OFF 방향과 양수 금액이 필요합니다.");
      amount = amount.stripTrailingZeros();
      if (amount.scale() > 18 || amount.precision() - (long) amount.scale() > 20)
        throw new IllegalArgumentException("금액 범위 초과");
    }
  }

  record Decision(
      UUID actorId, String requestId, UUID rampId, UUID adminId, Action action, String reason)
      implements RampTask {
    public Decision {
      SettlementTask.validate(actorId, requestId);
      Objects.requireNonNull(rampId);
      Objects.requireNonNull(action);
      if (reason == null || reason.isBlank() || reason.length() > 300)
        throw new IllegalArgumentException("사유는 1~300자입니다.");
    }
  }

  record Claim(UUID actorId, String requestId, UUID rampId, UUID owner) implements RampTask {
    public Claim {
      SettlementTask.validate(actorId, requestId);
      Objects.requireNonNull(rampId);
      Objects.requireNonNull(owner);
    }
  }

  record Report(
      UUID actorId, String requestId, UUID rampId, UUID owner, RampReply reply, RampReply funding)
      implements RampTask {
    public Report {
      SettlementTask.validate(actorId, requestId);
      Objects.requireNonNull(rampId);
      Objects.requireNonNull(owner);
      Objects.requireNonNull(reply);
    }
  }
}
