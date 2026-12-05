package dev.starterkit.core.util;

import java.math.BigDecimal;
import java.util.OptionalInt;

/**
 * Purpose: Parse optional integers and convert decimal input without silent rounding.
 * Dependencies: JDK.
 * Example: NumberUtils.parseInt("42").orElseThrow().
 */
public final class NumberUtils {
    private NumberUtils() {}

    public static OptionalInt parseInt(String input) {
        if (input == null) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(input.strip()));
        } catch (NumberFormatException exception) {
            return OptionalInt.empty();
        }
    }

    public static long toLongExact(String input) {
        return new BigDecimal(input).longValueExact();
    }
}
