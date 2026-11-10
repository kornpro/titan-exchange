package com.titanexchange.withdrawalsecurity;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TotpTest {
  @Test
  void rfc6238Sha1VectorsAndReplayWindow() {
    byte[] key = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    long[] times = {59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000L};
    String[] expected = {"94287082", "07081804", "14050471", "89005924", "69279037", "65353130"};
    for (int i = 0; i < times.length; i++)
      assertThat(Totp.code(key, times[i] / 30, 8)).isEqualTo(expected[i]);
    String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    assertThat(Totp.decode(secret)).isEqualTo(key);
    assertThat(Totp.match(secret, "287082", 1, -1)).isEqualTo(1);
    assertThat(Totp.match(secret, "287082", 1, 1)).isEqualTo(-1);
    assertThat(Totp.match(secret, "287082", 4, -1)).isEqualTo(-1);
    assertThat(Totp.match(secret, "28708x", 1, -1)).isEqualTo(-1);
    assertThat(Totp.newSecret()).matches("[A-Z2-7]{32}");
  }

  @Test
  void encryptedSecretsAreRandomizedAndBoundToTheCustomer() {
    var cipher = new OtpSecretCipher(true, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", 86400);
    UUID actor = UUID.randomUUID();
    String secret = Totp.newSecret();
    String encrypted = cipher.encrypt(actor, secret);
    assertThat(encrypted).doesNotContain(secret).isNotEqualTo(cipher.encrypt(actor, secret));
    assertThat(cipher.decrypt(actor, encrypted)).isEqualTo(secret);
    assertThatThrownBy(() -> cipher.decrypt(UUID.randomUUID(), encrypted))
        .isInstanceOf(IllegalStateException.class);
    var other = new OtpSecretCipher(true, "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", 86400);
    assertThatThrownBy(() -> other.decrypt(actor, encrypted))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new OtpSecretCipher(true, "", 86400))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new OtpSecretCipher(true, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
