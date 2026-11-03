package com.titanexchange.matching;

import java.math.BigDecimal;
import java.math.BigInteger;

/** DB의 NUMERIC(38,18)에 반올림 없이 저장할 수 있는지 확인합니다. */
final class DecimalValues {
  private DecimalValues() {}

  static void requireStorable(String name, BigDecimal value) {
    if (value == null) {
      throw new IllegalArgumentException(name + " 값이 필요합니다.");
    }
    BigDecimal normalized = value.stripTrailingZeros();
    int integerDigits = normalized.precision() - normalized.scale();
    if (normalized.scale() > 18 || integerDigits > 20) {
      throw new IllegalArgumentException(name + " 값이 DB의 금액 범위를 벗어났습니다.");
    }
  }

  static void requirePositive(String name, BigDecimal value) {
    requireStorable(name, value);
    if (value.signum() <= 0) {
      throw new IllegalArgumentException(name + " 값은 양수여야 합니다.");
    }
  }

  static void requireScale(String name, BigDecimal value, int decimalPlaces) {
    if (value.stripTrailingZeros().scale() > decimalPlaces) {
      throw new IllegalArgumentException(name + " 값이 자산의 소수 자릿수를 초과했습니다.");
    }
  }

  static void requireMultiple(String name, BigDecimal value, BigDecimal step) {
    BigDecimal normalizedStep = step.stripTrailingZeros();
    // 0.01의 배수인지는 소수 두 자리 안에 들어오는지로 알 수 있습니다.
    // 0.05처럼 10의 거듭제곱이 아닌 단위는 기존 나머지 계산을 사용합니다.
    if (normalizedStep.unscaledValue().equals(BigInteger.ONE)) {
      if (value.signum() == 0 || value.stripTrailingZeros().scale() <= normalizedStep.scale()) {
        return;
      }
      throw new IllegalArgumentException(name + " 값이 최소 단위의 배수가 아닙니다.");
    }
    if (value.remainder(step).signum() != 0) {
      throw new IllegalArgumentException(name + " 값이 최소 단위의 배수가 아닙니다.");
    }
  }
}
