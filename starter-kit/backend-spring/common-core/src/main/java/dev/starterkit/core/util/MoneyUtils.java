package dev.starterkit.core.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Locale;

/**
 * Purpose: Convert decimal amounts to minor units and format display values.
 * Dependencies: JDK. Callers supply the scale and rounding policy.
 * Example: MoneyUtils.toMinorUnits(new BigDecimal("12.34"), 2, RoundingMode.UNNECESSARY).
 */
public final class MoneyUtils {
    private MoneyUtils() {}

    public static long toMinorUnits(BigDecimal amount, int scale, RoundingMode rounding) {
        requireScale(scale);
        return amount.setScale(scale, rounding).unscaledValue().longValueExact();
    }

    public static BigDecimal fromMinorUnits(long units, int scale) {
        requireScale(scale);
        return BigDecimal.valueOf(units, scale);
    }

    public static String format(BigDecimal amount, Currency currency, Locale locale, RoundingMode rounding) {
        int fractionDigits = currency.getDefaultFractionDigits();
        requireScale(fractionDigits);
        NumberFormat format = NumberFormat.getCurrencyInstance(locale);
        format.setCurrency(currency);
        format.setMinimumFractionDigits(fractionDigits);
        format.setMaximumFractionDigits(fractionDigits);
        format.setRoundingMode(rounding);
        return format.format(amount);
    }

    private static void requireScale(int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("Scale cannot be negative");
        }
    }
}
