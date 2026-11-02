package com.titanexchange.admin;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class AdminKafkaServiceTest {
  @Test
  void boundsPendingRowsAndDoesNotMislabelSequenceDifferenceAsCount() {
    var mapper = mock(AdminKafkaMapper.class);
    when(mapper.progress()).thenReturn(new AdminKafkaMapper.Progress(100, 40, null));
    when(mapper.pending())
        .thenReturn(
            LongStream.rangeClosed(50, 70)
                .mapToObj(n -> new AdminKafkaMapper.Pending(n, 0, null, null))
                .toList());
    var status = new AdminKafkaService(mapper).read();
    assertThat(status.morePending()).isTrue();
    assertThat(status.pending()).hasSize(20);
    assertThat(status.pending().getFirst().commandSequence()).isEqualTo(50);
    assertThat(status.pending().getLast().commandSequence()).isEqualTo(69);
  }

  @Test
  void missingCheckpointIsNotReportedAsZero() {
    var mapper = mock(AdminKafkaMapper.class);
    assertThatThrownBy(() -> new AdminKafkaService(mapper).read())
        .hasMessage("KAFKA_CHECKPOINT_MISSING");
  }
}
