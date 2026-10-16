package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

public record AdminWithdrawalDecision(
    UUID actorId,
    String requestId,
    UUID withdrawalId,
    UUID adminId,
    Action action,
    String reason,
    String clientIp)
    implements TradingRequest {
  public enum Action {
    APPROVE,
    REJECT;

    public String permission() {
      return "WITHDRAWAL_" + name();
    }

    public String commandType() {
      return name() + "_WITHDRAWAL";
    }

    public String targetStatus() {
      return this == APPROVE ? "APPROVED" : "REJECTED";
    }
  }

  public AdminWithdrawalDecision {
    Objects.requireNonNull(actorId);
    Objects.requireNonNull(withdrawalId);
    Objects.requireNonNull(adminId);
    Objects.requireNonNull(action);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 키 오류");
    if (reason == null || reason.isBlank() || reason.length() > 1000)
      throw new IllegalArgumentException("사유는 1~1000자입니다.");
  }
}
