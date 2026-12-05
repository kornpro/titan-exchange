package dev.starterkit.core.util;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Purpose: Match bounded text with a caller-owned, precompiled pattern.
 * Dependencies: JDK regex. Pass trusted patterns with predictable runtime.
 * Example: RegexUtils.matches(Pattern.compile("[A-Z]+"), code, 20).
 */
public final class RegexUtils {
    private RegexUtils() {}

    public static boolean matches(Pattern pattern, String input, int maxLength) {
        requireLimit(maxLength);
        return input != null && input.length() <= maxLength && pattern.matcher(input).matches();
    }

    public static Optional<String> findFirst(Pattern pattern, String input, int maxLength) {
        requireLimit(maxLength);
        if (input == null || input.length() > maxLength) {
            return Optional.empty();
        }
        var matcher = pattern.matcher(input);
        return matcher.find() ? Optional.of(matcher.group()) : Optional.empty();
    }

    private static void requireLimit(int maxLength) {
        if (maxLength < 0) {
            throw new IllegalArgumentException("Input length limit cannot be negative");
        }
    }
}
