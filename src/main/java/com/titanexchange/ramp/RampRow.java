package com.titanexchange.ramp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** 견적의 금액/주소는 고정하고 진행 상태만 바꿉니다. */
public record RampRow(
    UUID id,
    UUID partnerId,
    UUID accountId,
    UUID marketId,
    UUID liquidityAccountId,
    UUID clearingAccountId,
    UUID feeAccountId,
    String direction,
    String inputAsset,
    String outputAsset,
    String feeAsset,
    BigDecimal inputAmount,
    BigDecimal outputAmount,
    BigDecimal liquidityAmount,
    BigDecimal price,
    BigDecimal fee,
    String source,
    String beneficiary,
    Instant expiresAt,
    int fundingSeconds,
    Instant fundingDueAt,
    String status,
    String phase,
    BigDecimal funded,
    BigDecimal paid,
    BigDecimal refunded,
    BigDecimal inputReserved,
    BigDecimal outputReserved,
    BigDecimal liquidityReserved,
    String fundingProvider,
    String transferProvider,
    Instant fundedAt,
    Instant completedAt,
    boolean traded,
    int attempts,
    UUID owner,
    Instant leaseUntil,
    Instant nextAt,
    String checkStatus,
    UUID rootUuid,
    UUID parentUuid,
    Instant createdAt) {
  public boolean terminal() {
    return java.util.Set.of("COMPLETED", "REFUNDED", "PAYOUT_REJECTED").contains(status);
  }
}
