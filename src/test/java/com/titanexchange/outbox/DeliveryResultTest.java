package com.titanexchange.outbox;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DeliveryResultTest {
  @Test
  void successRetryAndTerminalResponsesAreExplicit() {
    assertThat(DeliveryResult.http(204).outcome()).isEqualTo("SUCCEEDED");
    for (int status : new int[] {408, 429, 500, 503})
      assertThat(DeliveryResult.http(status).retry()).isTrue();
    for (int status : new int[] {301, 400, 401, 403, 404, 409})
      assertThat(DeliveryResult.http(status).retry()).isFalse();
    assertThat(DeliveryResult.unknown().outcome()).isEqualTo("UNKNOWN");
  }

  @Test
  void productionEndpointMustBeConfiguredHttps() {
    var config = new OutboxConfiguration();
    try (var client = config.outboxHttpClient()) {
      for (String url :
          new String[] {
            "",
            "http://localhost/hook",
            "https://user:secret@example.com/hook",
            "https://example.com/hook#fragment"
          }) {
        assertThatThrownBy(() -> config.outboxSender(client, url, ""))
            .isInstanceOf(IllegalArgumentException.class);
      }
    }
  }
}
