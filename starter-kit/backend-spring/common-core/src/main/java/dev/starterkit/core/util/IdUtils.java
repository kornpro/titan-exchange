package dev.starterkit.core.util;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Purpose: Generate random identifiers and opaque random tokens.
 * Dependencies: JDK.
 * Example: IdUtils.randomToken(32) returns a URL-safe token with 256 bits of randomness.
 */
public final class IdUtils {
    private static final SecureRandom RANDOM = new SecureRandom();

    private IdUtils() {}

    public static UUID uuid() {
        return UUID.randomUUID();
    }

    public static String randomToken(int bytes) {
        if (bytes < 16 || bytes > 256) {
            throw new IllegalArgumentException("Token size must be 16–256 bytes");
        }
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
