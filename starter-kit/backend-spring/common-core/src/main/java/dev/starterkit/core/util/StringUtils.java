package dev.starterkit.core.util;

import java.text.Normalizer;

/**
 * Purpose: Normalize optional input and truncate text by Unicode code point.
 * Dependencies: JDK.
 * Example: StringUtils.trimToNull(formValue).
 */
public final class StringUtils {
    private StringUtils() {}

    public static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : Normalizer.normalize(stripped, Normalizer.Form.NFC);
    }

    public static String truncate(String value, int maxCodePoints) {
        if (maxCodePoints < 0) {
            throw new IllegalArgumentException("Maximum length cannot be negative");
        }
        int length = value.codePointCount(0, value.length());
        return value.substring(0, value.offsetByCodePoints(0, Math.min(length, maxCodePoints)));
    }
}
