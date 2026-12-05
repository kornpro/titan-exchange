package dev.starterkit.core.util;

/**
 * Purpose: Hide all but a trailing portion of a sensitive display value.
 * Dependencies: JDK.
 * Example: MaskingUtils.keepLast("12345678", 4) returns "****5678".
 */
public final class MaskingUtils {
    private MaskingUtils() {}

    public static String keepLast(String value, int visible) {
        if (visible < 0) {
            throw new IllegalArgumentException("Visible length cannot be negative");
        }
        if (value == null || value.isEmpty()) {
            return value;
        }
        int length = value.codePointCount(0, value.length());
        int hidden = visible >= length ? length : length - visible;
        return "*".repeat(hidden) + value.substring(value.offsetByCodePoints(0, hidden));
    }

    public static String email(String address) {
        if (address == null) {
            return null;
        }
        int separator = address.indexOf('@');
        if (separator <= 0 || separator != address.lastIndexOf('@') || separator == address.length() - 1) {
            return keepLast(address, 0);
        }
        return keepLast(address.substring(0, separator), 0) + address.substring(separator);
    }
}
