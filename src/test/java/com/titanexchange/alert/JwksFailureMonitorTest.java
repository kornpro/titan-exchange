package com.titanexchange.alert;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.*;
import org.junit.jupiter.api.Test;

class JwksFailureMonitorTest {
  @Test
  void thresholdRecoveryAndWindowBoundary() {
    Clock clock = mock(Clock.class);
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    when(clock.instant()).thenReturn(start);
    var monitor = new JwksFailureMonitor(clock);
    monitor.failed();
    monitor.failed();
    assertThat(monitor.pending()).isNull();
    monitor.succeeded();
    monitor.failed();
    monitor.failed();
    assertThat(monitor.pending()).isNull();
    when(clock.instant()).thenReturn(start.plusSeconds(60));
    monitor.failed();
    assertThat(monitor.pending()).isNull();
    monitor.failed();
    monitor.failed();
    assertThat(monitor.pending()).isNotNull();
  }

  @Test
  void pendingSurvivesRecoveryAndCooldownSuppressesNewAlert() {
    Clock clock = mock(Clock.class);
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    when(clock.instant()).thenReturn(start);
    var monitor = new JwksFailureMonitor(clock);
    monitor.failed();
    monitor.failed();
    monitor.failed();
    var first = monitor.pending();
    monitor.succeeded();
    assertThat(monitor.pending()).isEqualTo(first);
    monitor.stored(first);
    when(clock.instant()).thenReturn(start.plusSeconds(299));
    monitor.failed();
    monitor.failed();
    monitor.failed();
    assertThat(monitor.pending()).isNull();
    when(clock.instant()).thenReturn(start.plusSeconds(300));
    monitor.failed();
    assertThat(monitor.pending()).isNotNull().isNotEqualTo(first);
  }

  @Test
  void concurrentFailuresKeepOnePendingCause() throws Exception {
    var monitor = new JwksFailureMonitor(Clock.systemUTC());
    try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 100; i++) workers.submit(monitor::failed);
    }
    var first = monitor.pending();
    assertThat(first).isNotNull();
    monitor.failed();
    assertThat(monitor.pending()).isEqualTo(first);
  }
}
