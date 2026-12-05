package dev.starterkit.core.util;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.SecretKey;

/**
 * Purpose: Compute SHA-256 checksums and authenticate messages with HMAC-SHA-256.
 * Dependencies: JDK cryptography; the caller supplies and stores the HMAC key.
 * Example: CryptoUtils.sha256Hex(bytes) for a file checksum.
 */
public final class CryptoUtils {
    private CryptoUtils() {}

    public static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public static byte[] hmacSha256(byte[] data, SecretKey key) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        return mac.doFinal(data);
    }

    public static boolean verifyHmacSha256(byte[] data, SecretKey key, byte[] signature)
            throws GeneralSecurityException {
        return MessageDigest.isEqual(hmacSha256(data, key), signature);
    }
}
