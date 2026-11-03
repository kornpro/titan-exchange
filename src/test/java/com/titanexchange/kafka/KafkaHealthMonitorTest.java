package com.titanexchange.kafka;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class KafkaHealthMonitorTest {
  @Test
  void observesBacklogRecoveryAndUnknownWithoutPretendingSuccess() {
    var backlog = mock(KafkaBacklog.class);
    var progress = mock(KafkaConsumerProgress.class);
    var monitor = new KafkaHealthMonitor(backlog, progress, mock(KafkaIncidentService.class));
    when(backlog.full()).thenReturn(true, false).thenThrow(new IllegalStateException());
    when(progress.read())
        .thenReturn(
            new KafkaConsumerProgress.Status("WITHIN_THRESHOLD", Instant.now(), 1L, 1L, 0L, 1000));
    assertThat(monitor.check()).isEqualTo("BACKLOG_FULL/WITHIN_THRESHOLD");
    assertThat(monitor.check()).isEqualTo("BACKLOG_BELOW_LIMIT/WITHIN_THRESHOLD");
    assertThat(monitor.check()).isEqualTo("CHECK_FAILED");
  }

  @Test
  void disabledKafkaDoesNotQueryBacklog() {
    var mapper = mock(KafkaOrderMapper.class);
    assertThat(new KafkaBacklog(mapper, false, 10).full()).isFalse();
    verifyNoInteractions(mapper);
    assertThatThrownBy(() -> new KafkaBacklog(mapper, true, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
