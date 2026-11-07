package com.titanexchange.partner;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;

class PartnerSignatureTest {
  @Test
  void signatureBindsKeyTimeEventAndExactBody() {
    byte[] key = new byte[32];
    String signature = PartnerSignature.sign(key, "v1", 1000, "event", "{\"a\":1}");
    // Python hmac/hashlib로 계산한 교차 언어 계약값입니다.
    assertThat(signature)
        .isEqualTo("718abe377ebdbd44be775a4dfeb023fbdd1f63eb2db6a12a88304fe2f5fbaddc");
    assertThat(PartnerSignature.verify(key, "v1", 1000, "event", "{\"a\":1}", signature, 1000))
        .isTrue();
    assertThat(PartnerSignature.verify(key, "v2", 1000, "event", "{\"a\":1}", signature, 1000))
        .isFalse();
    assertThat(PartnerSignature.verify(key, "v1", 1000, "other", "{\"a\":1}", signature, 1000))
        .isFalse();
    assertThat(PartnerSignature.verify(key, "v1", 1000, "event", "{\"a\":2}", signature, 1000))
        .isFalse();
    assertThat(PartnerSignature.verify(key, "v1", 1000, "event", "{\"a\":1}", signature, 1301))
        .isFalse();
    assertThat(PartnerSignature.verify(key, "v1", 1000, "event", "{\"a\":1}", signature, 699))
        .isFalse();
  }

  @Test
  void callbackSettingsRequireConfiguredHttpsHostAndKey() {
    var keys =
        new PartnerCallbackKeys(
            "{\"v1\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}", "localhost");
    assertThat(keys.endpoint("https://localhost:18446/hook").getHost()).isEqualTo("localhost");
    assertThatThrownBy(() -> keys.endpoint("http://localhost/hook"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> keys.endpoint("https://unapproved.example/hook"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> keys.endpoint("https://localhost/hook?token=bad"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> keys.key("unknown")).isInstanceOf(IllegalArgumentException.class);
  }
}
