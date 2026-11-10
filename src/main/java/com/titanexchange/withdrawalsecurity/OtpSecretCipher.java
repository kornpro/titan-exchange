package com.titanexchange.withdrawalsecurity;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** DB 유출만으로 OTP 비밀을 읽지 못하게 합니다. 키는 DB·Git 밖에서 공급합니다. */
@Component
public final class OtpSecretCipher {
  private final SecretKeySpec key;
  private final boolean enabled;
  private final long waitSeconds;

  public OtpSecretCipher(
      @Value("${titan.withdrawal-security.enabled:false}") boolean enabled,
      @Value("${titan.withdrawal-security.encryption-key:}") String encoded,
      @Value("${titan.withdrawal-security.wait-seconds:86400}") long waitSeconds) {
    this.enabled = enabled;
    this.waitSeconds = waitSeconds;
    if (waitSeconds < 60 || waitSeconds > 604800)
      throw new IllegalArgumentException("주소 대기 시간은 60초~7일입니다.");
    if (!enabled) {
      key = null;
      return;
    }
    try {
      byte[] bytes = Base64.getDecoder().decode(encoded);
      if (bytes.length != 32) throw new IllegalArgumentException();
      key = new SecretKeySpec(bytes, "AES");
    } catch (IllegalArgumentException error) {
      throw new IllegalArgumentException("WITHDRAWAL_SECURITY_KEY는 Base64 인코딩한 32바이트 키가 필요합니다.");
    }
  }

  public boolean enabled() {
    return enabled;
  }

  public long waitSeconds() {
    return waitSeconds;
  }

  String encrypt(UUID actor, String secret) {
    byte[] nonce = new byte[12];
    new SecureRandom().nextBytes(nonce);
    byte[] encrypted =
        crypt(Cipher.ENCRYPT_MODE, actor, nonce, secret.getBytes(StandardCharsets.US_ASCII));
    return "v1:"
        + Base64.getEncoder()
            .encodeToString(
                ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce)
                    .put(encrypted)
                    .array());
  }

  String decrypt(UUID actor, String value) {
    if (!value.startsWith("v1:")) throw new IllegalStateException("OTP 암호문 버전 오류");
    byte[] bytes = Base64.getDecoder().decode(value.substring(3));
    if (bytes.length < 29) throw new IllegalStateException("OTP 암호문 길이 오류");
    return new String(
        crypt(
            Cipher.DECRYPT_MODE,
            actor,
            java.util.Arrays.copyOfRange(bytes, 0, 12),
            java.util.Arrays.copyOfRange(bytes, 12, bytes.length)),
        StandardCharsets.US_ASCII);
  }

  private byte[] crypt(int mode, UUID actor, byte[] nonce, byte[] value) {
    if (key == null) throw new IllegalStateException("출금 주소 보안 비활성");
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, key, new GCMParameterSpec(128, nonce));
      cipher.updateAAD(("titan-otp-v1:" + actor).getBytes(StandardCharsets.UTF_8));
      return cipher.doFinal(value);
    } catch (java.security.GeneralSecurityException error) {
      throw new IllegalStateException("OTP 비밀 암복호화 실패", error);
    }
  }
}
