package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

/** 시장 상태만 변경합니다. 주문·잔고·체결 이력은 수정하지 않습니다. */
public record AdminMarketChange(
    UUID actorId,
    String requestId,
    UUID marketId,
    UUID adminId,
    Action action,
    String reason,
    String clientIp)
    implements TradingRequest {
  public enum Action {
    PAUSE,
    RESUME;

    public String permission() {
      return "MARKET_" + name();
    }

    public String commandType() {
      return name() + "_MARKET";
    }

    public String targetStatus() {
      return this == PAUSE ? "PAUSED" : "OPEN";
    }
  }

  public AdminMarketChange {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(marketId);
    Objects.requireNonNull(adminId);
    Objects.requireNonNull(action);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 ID는 1~128자여야 합니다.");
    if (reason == null || reason.isBlank() || reason.length() > 1000)
      throw new IllegalArgumentException("변경 사유는 1~1000자여야 합니다.");
  }
}
