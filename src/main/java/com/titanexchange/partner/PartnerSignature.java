package com.titanexchange.partner;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 원문 본문 그대로 서명합니다. JSON을 파싱한 뒤 다시 직렬화해서 검증하지 않습니다. */
public final class PartnerSignature {
  private PartnerSignature() {}

  public static String sign(byte[] key, String keyId, long timestamp, String eventId, String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      String message = keyId + "\n" + timestamp + "\n" + eventId + "\n" + body;
      return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException error) {
      throw new IllegalStateException(error);
    }
  }

  public static boolean verify(
      byte[] key,
      String keyId,
      long timestamp,
      String eventId,
      String body,
      String signature,
      long now) {
    if (timestamp < now - 300
        || timestamp > now + 300
        || signature == null
        || !signature.matches("[a-f0-9]{64}")) return false;
    return MessageDigest.isEqual(
        sign(key, keyId, timestamp, eventId, body).getBytes(StandardCharsets.US_ASCII),
        signature.getBytes(StandardCharsets.US_ASCII));
  }
}
