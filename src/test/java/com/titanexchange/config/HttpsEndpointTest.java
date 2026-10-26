package com.titanexchange.config;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;

class HttpsEndpointTest {
  @Test
  void httpsLocalAndRemoteAddressesRemainUsable() {
    for (String address :
        new String[] {
          "https://auth.example.com/realm",
          "https://localhost:18443/jwks",
          "HTTPS://example.com:443/hook",
          "https://[::1]:8443/hook",
          "https://example.com/jwks?version=2"
        }) assertThat(HttpsEndpoint.require(address).toString()).isEqualTo(address);
  }

  @Test
  void invalidAddressesDoNotExposeTheirValuesOrParserCause() {
    for (String address :
        new String[] {
          null,
          "",
          "http://example.com",
          "https:///realm",
          "https:realm",
          "https://name:secret@example.com",
          "https://example.com/#secret",
          "https://example.com:0",
          "https://example.com:65536",
          "https://example.com:abc",
          "https://example.com/bad secret",
          "//example.com"
        }) {
      assertThatThrownBy(() -> HttpsEndpoint.require(address))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageNotContaining("secret")
          .hasNoCause();
    }
  }

  @Test
  void customerConfigurationRejectsInvalidIssuerAndJwksBeforeNetworkAccess() {
    var config = new CustomerJwtConfiguration();
    assertThatThrownBy(
            () ->
                config.customerJwtDecoder(
                    null,
                    null,
                    "https://example.com/realm?secret=value",
                    "https://example.com/jwks",
                    "audience"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("secret")
        .hasNoCause();
    assertThatThrownBy(
            () ->
                config.customerJwtDecoder(
                    null,
                    null,
                    "https://example.com/realm",
                    "https://user:secret@example.com/jwks",
                    "audience"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("secret")
        .hasNoCause();
  }

  @Test
  void issuerRejectsQueryButKeepsExactConfiguredIdentity() {
    assertThatThrownBy(() -> HttpsEndpoint.issuer("https://example.com/realm?secret=value"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("secret");
    assertThat(HttpsEndpoint.issuer("https://example.com/Realm/").toString())
        .isEqualTo("https://example.com/Realm/");
  }
}
