package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 한 계정·자산의 보관된 전체 원장과 현재 잔고를 비교합니다. */
public record BalanceCheck(
    String accountId, String asset, Instant checkedAt, long entryCount, List<Bucket> buckets) {
  public boolean passed() {
    for (Bucket bucket : buckets) {
      if (!bucket.passed()) return false;
    }
    return true;
  }

  public record Bucket(String name, BigDecimal expected, BigDecimal actual) {
    public boolean passed() {
      return expected.compareTo(actual) == 0;
    }

    public String expectedText() {
      return text(expected);
    }

    public String actualText() {
      return text(actual);
    }

    public String differenceText() {
      return text(actual.subtract(expected));
    }

    private static String text(BigDecimal value) {
      return value.stripTrailingZeros().toPlainString();
    }
  }
}
