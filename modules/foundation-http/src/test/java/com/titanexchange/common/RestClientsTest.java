package com.titanexchange.common;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RestClientsTest {
  @Test
  void rejectsUnboundedTimeoutBeforeSendingAnyRequest() {
    assertThrows(IllegalArgumentException.class, () -> RestClients.transport(Duration.ZERO));
    try (var transport = RestClients.transport(Duration.ofSeconds(1))) {
      assertThrows(IllegalArgumentException.class,
          () -> RestClients.create(transport, Duration.ZERO));
      assertThrows(IllegalArgumentException.class,
          () -> RestClients.create(transport, Duration.ofSeconds(-1)));
    }
  }
}
