package com.titanexchange.admin;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AdminEndpointConfigurationTest {
  @Test
  void rejectsMalformedIssuerBeforeDiscovery() {
    var config = new AdminSecurityConfiguration();
    for (String issuer :
        new String[] {
          "https:///realm", "https://user:secret@example.com/realm",
          "https://example.com/realm#secret", "https://example.com/realm?secret=value"
        }) {
      assertThatThrownBy(() -> config.adminClients(issuer, "client", "password"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageNotContaining("secret")
          .hasNoCause();
    }
  }
}
