package com.titanexchange.matching;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class DecimalValuesTest {
  @Test
  void decimalStepsPreserveExactMultipleRule() {
    String[] steps = {"0.000000000000000001", "0.0100", "1", "100", "0.05", "2.5"};
    String[] values = {
      "0",
      "0.00",
      "0.001",
      "0.0100",
      "0.05",
      "1.23",
      "100",
      "100.01",
      "-100",
      "-0.001",
      "99999999999999999999.999999999999999999"
    };
    for (String stepText : steps) {
      BigDecimal step = new BigDecimal(stepText);
      for (String valueText : values) {
        BigDecimal value = new BigDecimal(valueText);
        boolean multiple = value.remainder(step).signum() == 0;
        if (multiple) {
          assertThatCode(() -> DecimalValues.requireMultiple("value", value, step))
              .doesNotThrowAnyException();
        } else {
          assertThatThrownBy(() -> DecimalValues.requireMultiple("value", value, step))
              .isInstanceOf(IllegalArgumentException.class)
              .hasMessageContaining("최소 단위의 배수");
        }
      }
    }
  }
}
