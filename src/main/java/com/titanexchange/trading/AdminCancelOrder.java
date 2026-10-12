package com.titanexchange.trading;

import java.util.Objects;
import java.util.UUID;

/** 관리자 본인의 인증 주체를 기록합니다. 고객을 가장하지 않습니다. */
public record AdminCancelOrder(
    UUID actorId, String requestId, UUID orderId, UUID adminId, String reason, String clientIp)
    implements TradingRequest {
  public AdminCancelOrder {
    new CancelOrder(actorId, requestId, orderId);
    Objects.requireNonNull(adminId);
    if (reason == null || reason.isBlank() || reason.length() > 1000)
      throw new IllegalArgumentException("취소 사유는 1~1000자여야 합니다.");
  }
}
