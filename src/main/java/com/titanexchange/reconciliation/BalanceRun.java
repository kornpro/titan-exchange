package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 저장 시점의 증거입니다. 이후 잔고가 바뀌어도 다시 계산하지 않습니다. */
public record BalanceRun(
    String id,
    String adminId,
    String requestId,
    String accountId,
    String asset,
    Instant checkedAt,
    Instant recordedAt,
    long entryCount,
    BigDecimal expectedAvailable,
    BigDecimal actualAvailable,
    BigDecimal expectedReserved,
    BigDecimal actualReserved,
    String rootUuid,
    String uuid) {
  public BalanceCheck result() {
    return new BalanceCheck(
        accountId,
        asset,
        checkedAt,
        entryCount,
        List.of(
            new BalanceCheck.Bucket("사용 가능", expectedAvailable, actualAvailable),
            new BalanceCheck.Bucket("예약", expectedReserved, actualReserved)));
  }

  public boolean passed() {
    return result().passed();
  }
}
