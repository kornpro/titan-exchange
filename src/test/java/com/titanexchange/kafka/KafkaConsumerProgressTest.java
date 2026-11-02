package com.titanexchange.kafka;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

class KafkaConsumerProgressTest {
  KafkaOrderClients clients = mock(KafkaOrderClients.class);
  KafkaConsumer<String, String> consumer = mock(KafkaConsumer.class);
  TopicPartition partition = new TopicPartition("orders", 0);

  KafkaConsumerProgress probe(Long committed, long beginning, long end) {
    when(clients.consumer()).thenReturn(consumer);
    when(clients.topic()).thenReturn("orders");
    when(consumer.partitionsFor(eq("orders"), any(Duration.class)))
        .thenReturn(List.of(new PartitionInfo("orders", 0, null, null, null)));
    when(consumer.beginningOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(partition, beginning));
    when(consumer.endOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(partition, end));
    when(consumer.committed(anySet(), any(Duration.class)))
        .thenReturn(
            committed == null ? Map.of() : Map.of(partition, new OffsetAndMetadata(committed)));
    return new KafkaConsumerProgress(clients, true, 10);
  }

  @Test
  void reportsDistanceAndCachesWithoutJoiningGroup() {
    var probe = probe(20L, 0, 30);
    var result = probe.read();
    assertThat(result.state()).isEqualTo("WARNING");
    assertThat(result.offsetDistance()).isEqualTo(10);
    assertThat(probe.read()).isSameAs(result);
    verify(clients, times(1)).consumer();
    verify(consumer, never()).subscribe(anyCollection());
    verify(consumer, never()).poll(any(Duration.class));
    verify(consumer, never()).commitSync();
  }

  @Test
  void distinguishesMissingExpiredAndConcurrentPositions() {
    assertThat(probe(null, 0, 30).read().state()).isEqualTo("NO_CHECKPOINT");
    assertThat(probe(2L, 10, 30).read().state()).isEqualTo("RETENTION_GAP");
    assertThat(probe(31L, 0, 30).read().state()).isEqualTo("RECHECK_REQUIRED");
    assertThat(probe(30L, 0, 30).read().offsetDistance()).isZero();
  }

  @Test
  void failureIsUnknownAndDisabledDoesNotConnect() {
    var probe = probe(20L, 0, 30);
    when(consumer.endOffsets(anyCollection(), any(Duration.class)))
        .thenThrow(new IllegalStateException());
    assertThat(probe.read().state()).isEqualTo("UNAVAILABLE");
    assertThat(probe.read().offsetDistance()).isNull();
    clearInvocations(clients);
    assertThat(new KafkaConsumerProgress(clients, false, 10).read().state()).isEqualTo("DISABLED");
    verifyNoInteractions(clients);
  }
}
