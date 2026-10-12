package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 한 주문을 같은 DB 스냅샷에서 읽어 비교한 결과입니다. */
public record OrderCheck(String orderId, Instant checkedAt, long tradeCount, List<Item> items) {
  public boolean passed() {
    for (Item item : items) {
      if (!item.passed()) return false;
    }
    return true;
  }

  public record Item(String name, String expected, String actual, boolean passed) {
    static Item amount(String name, BigDecimal expected, BigDecimal actual) {
      return new Item(name, text(expected), text(actual), expected.compareTo(actual) == 0);
    }

    static Item text(String name, String expected, String actual) {
      return new Item(name, expected, actual, expected.equals(actual));
    }

    private static String text(BigDecimal value) {
      return value.stripTrailingZeros().toPlainString();
    }
  }
}
