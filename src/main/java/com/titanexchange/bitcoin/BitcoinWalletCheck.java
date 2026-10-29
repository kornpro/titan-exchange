package com.titanexchange.bitcoin;

import java.math.BigDecimal;
import java.time.Instant;

/** MATCH는 두 번의 관측에서 잔고가 일치했다는 뜻이며 지갑 보안·전체 원장의 완전성 증명은 아닙니다. */
public record BitcoinWalletCheck(
    Status status,
    Instant checkedAt,
    String message,
    BitcoinRpc.WalletBalance wallet,
    BigDecimal opening,
    BigDecimal clearing,
    BigDecimal expected,
    BigDecimal difference) {
  public enum Status {
    MATCH,
    MISMATCH,
    IN_PROGRESS,
    REVIEW_REQUIRED,
    BASELINE_REQUIRED,
    UNAVAILABLE
  }
}
