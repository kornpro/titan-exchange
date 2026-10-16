package com.titanexchange.trading;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** 신뢰하는 모의 관찰자가 보내는 내부 명령입니다. 고객 HTTP 입력으로 노출하지 않습니다. */
public record ObserveDeposit(
    UUID actorId,
    String requestId,
    String asset,
    String transactionHash,
    long eventIndex,
    String address,
    String memo,
    BigDecimal amount,
    int confirmations,
    boolean valid)
    implements TradingRequest {
  public ObserveDeposit {
    Objects.requireNonNull(actorId);
    text(requestId, 128);
    text(asset, 20);
    text(transactionHash, 256);
    text(address, 256);
    if (memo == null || memo.length() > 128) throw new IllegalArgumentException("메모 길이 오류");
    if (eventIndex < 0 || confirmations < 0 || amount == null || amount.signum() <= 0)
      throw new IllegalArgumentException("입금 값 오류");
    amount = amount.stripTrailingZeros();
    if (amount.scale() > 18 || amount.precision() - (long) amount.scale() > 20)
      throw new IllegalArgumentException("입금 금액 범위 오류");
  }

  private static void text(String value, int max) {
    if (value == null || value.isBlank() || value.length() > max)
      throw new IllegalArgumentException("입금 문자열 범위 오류");
  }
}
