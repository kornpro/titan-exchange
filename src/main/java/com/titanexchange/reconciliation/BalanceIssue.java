package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record BalanceIssue(
    String batchId,
    String accountId,
    String asset,
    String outcome,
    Instant checkedAt,
    Long entryCount,
    BigDecimal expectedAvailable,
    BigDecimal actualAvailable,
    BigDecimal expectedReserved,
    BigDecimal actualReserved,
    String errorCode,
    String uuid) {
  public List<BalanceCheck.Bucket> buckets() {
    if (outcome.equals("ERROR")) return List.of();
    return List.of(
        new BalanceCheck.Bucket("사용 가능", expectedAvailable, actualAvailable),
        new BalanceCheck.Bucket("예약", expectedReserved, actualReserved));
  }
}
