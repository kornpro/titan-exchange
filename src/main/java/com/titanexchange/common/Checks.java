package com.titanexchange.common;

import java.time.Duration;
import java.time.Instant;

/** 업무가 전달한 제한과 오류 설명을 사용합니다. 거래 규칙이나 트랜잭션을 결정하지 않습니다. */
public final class Checks {
  private Checks() {}

  public static void exactlyOne(int rows, String message) {
    if (rows != 1) throw new IllegalStateException(message);
  }

  public static void timeRange(Instant from, Instant to, Duration maximum, String message) {
    if (from == null
        || to == null
        || !from.isBefore(to)
        || Duration.between(from, to).compareTo(maximum) > 0)
      throw new IllegalArgumentException(message);
  }
}
