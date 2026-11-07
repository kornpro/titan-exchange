package com.titanexchange.rustlab;

import java.math.BigInteger;

/** 비교용 계약: 음수 금액 금지, 0~10000 bp, 소수 최소 단위 버림. */
public final class JavaFees {
  public static final int MAX_BATCH = 4096;
  private static final BigInteger DENOMINATOR = BigInteger.valueOf(10_000);

  private JavaFees() {}

  static void validate(long[] amounts, long rate, long[] output) {
    if (amounts == null || output == null || amounts == output
        || amounts.length > MAX_BATCH || output.length != amounts.length) {
      throw new IllegalArgumentException("서로 다른 같은 길이의 배열(최대 4096개)이 필요합니다.");
    }
    if (rate < 0 || rate > 10_000) throw new IllegalArgumentException("요율은 0~10000 bp입니다.");
    for (long amount : amounts) {
      if (amount < 0) throw new IllegalArgumentException("금액은 음수일 수 없습니다.");
    }
  }

  public static void reference(long[] amounts, long rate, long[] output) {
    validate(amounts, rate, output);
    BigInteger multiplier = BigInteger.valueOf(rate);
    for (int i = 0; i < amounts.length; i++) {
      output[i] = BigInteger.valueOf(amounts[i]).multiply(multiplier)
          .divide(DENOMINATOR).longValueExact();
    }
  }

  public static void optimized(long[] amounts, long rate, long[] output) {
    validate(amounts, rate, output);
    for (int i = 0; i < amounts.length; i++) {
      // 몫과 나머지로 나누면 amount * rate 중간값이 long을 넘지 않습니다.
      long whole = amounts[i] / 10_000;
      long remainder = amounts[i] % 10_000;
      output[i] = whole * rate + remainder * rate / 10_000;
    }
  }
}
