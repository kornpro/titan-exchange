package com.titanexchange.replay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class ReplayHash {
  private ReplayHash() {}

  static String of(String body) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static void verify(String body, String checksum) {
    if (!of(body).equals(checksum)) throw new IllegalStateException("REPLAY_CHECKSUM_MISMATCH");
  }
}
