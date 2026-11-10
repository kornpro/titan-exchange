package com.titanexchange.withdrawalsecurity;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** RFC 6238: 30초 단위, SHA-1, 6자리. 일회성 소비와 시도 제한은 DB 서비스가 담당합니다. */
public final class Totp {
  private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  private Totp() {}

  public static String newSecret() {
    byte[] bytes = new byte[20];
    new SecureRandom().nextBytes(bytes);
    StringBuilder result = new StringBuilder(32);
    int buffer = 0, bits = 0;
    for (byte value : bytes) {
      buffer = (buffer << 8) | (value & 255);
      bits += 8;
      while (bits >= 5) {
        bits -= 5;
        result.append(ALPHABET.charAt((buffer >>> bits) & 31));
      }
    }
    return result.toString();
  }

  static byte[] decode(String secret) {
    if (secret == null || !secret.matches("[A-Z2-7]{32}"))
      throw new IllegalArgumentException("OTP 비밀 형식 오류");
    byte[] result = new byte[20];
    int buffer = 0, bits = 0, index = 0;
    for (char value : secret.toCharArray()) {
      buffer = (buffer << 5) | ALPHABET.indexOf(value);
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        result[index++] = (byte) (buffer >>> bits);
      }
    }
    return result;
  }

  public static String code(String secret, long step) {
    return code(decode(secret), step, 6);
  }

  static String code(byte[] key, long step, int digits) {
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(key, "HmacSHA1"));
      byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
      int offset = hash[hash.length - 1] & 15;
      int value = ByteBuffer.wrap(hash, offset, 4).getInt() & 0x7fffffff;
      int modulus = digits == 8 ? 100000000 : 1000000;
      return String.format(java.util.Locale.ROOT, "%0" + digits + "d", value % modulus);
    } catch (java.security.GeneralSecurityException error) {
      throw new IllegalStateException("OTP 계산 불가", error);
    }
  }

  static long match(String secret, String input, long current, long last) {
    if (input == null || !input.matches("[0-9]{6}")) return -1;
    for (long step = current - 1; step <= current + 1; step++) {
      if (step > last
          && MessageDigest.isEqual(
              code(secret, step).getBytes(StandardCharsets.US_ASCII),
              input.getBytes(StandardCharsets.US_ASCII))) return step;
    }
    return -1;
  }
}
