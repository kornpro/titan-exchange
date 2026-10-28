package com.titanexchange.trading;

import java.math.BigDecimal;
import java.util.UUID;

/** 신뢰하는 regtest 작업자만 제출합니다. 관찰과 조건부 잔고 반영을 한 거래로 묶습니다. */
public record CollectBitcoinDeposit(
    UUID actorId,
    String requestId,
    String transactionHash,
    long outputIndex,
    String address,
    BigDecimal amount,
    int confirmations,
    boolean valid)
    implements TradingRequest {
  public CollectBitcoinDeposit {
    if (requestId == null || requestId.length() > 100)
      throw new IllegalArgumentException("입금 수집 키 오류");
    new ObserveDeposit(
        actorId,
        requestId,
        "RBTC",
        transactionHash,
        outputIndex,
        address,
        "",
        amount,
        confirmations,
        valid);
    if (!transactionHash.matches("[0-9a-f]{64}") || !address.startsWith("bcrt1"))
      throw new IllegalArgumentException("regtest 입금 식별자 오류");
  }
}
