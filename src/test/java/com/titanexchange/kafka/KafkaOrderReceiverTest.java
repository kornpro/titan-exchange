package com.titanexchange.kafka;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titanexchange.trading.OrderOutcome;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class KafkaOrderReceiverTest {
  private final KafkaOrderInbox inbox = mock(KafkaOrderInbox.class);
  private final Consumer<String, String> consumer = mock(Consumer.class);
  private final KafkaMarketRefresh refresh = mock(KafkaMarketRefresh.class);
  private final KafkaOrderReceiver receiver = new KafkaOrderReceiver(inbox, refresh);

  private KafkaOrderEvent event() {
    UUID root = UUID.randomUUID();
    var result =
        new OrderOutcome(
            UUID.randomUUID(),
            "ORDER_ACCEPTED",
            UUID.randomUUID(),
            "OPEN",
            "0",
            "0",
            "1",
            root,
            UUID.randomUUID());
    return new KafkaOrderEvent(1, UUID.randomUUID(), 10, root, UUID.randomUUID(), result);
  }

  private ConsumerRecord<String, String> record(KafkaOrderEvent event) {
    return new ConsumerRecord<>(
        "orders", 0, 7, "orders", JsonMapper.builder().build().writeValueAsString(event));
  }

  @Test
  void commitsOnlyProcessedOffsetAfterDatabaseReturns() {
    var event = event();
    when(inbox.receive(event)).thenReturn(true);
    receiver.receive(consumer, record(event));
    var order = inOrder(inbox, refresh, consumer);
    order.verify(inbox).receive(event);
    order.verify(refresh).refresh(event);
    order
        .verify(consumer)
        .commitSync(Map.of(new TopicPartition("orders", 0), new OffsetAndMetadata(8)));
  }

  @Test
  void databaseFailureNeverCommitsOffset() {
    when(inbox.receive(any())).thenThrow(new IllegalStateException("database unavailable"));
    assertThatThrownBy(() -> receiver.receive(consumer, record(event())))
        .hasMessage("database unavailable");
    verifyNoInteractions(consumer);
  }

  @Test
  void duplicateRetriesRefreshAndCommitsOnlyAfterSuccess() {
    var event = event();
    when(inbox.receive(event)).thenReturn(false);
    doThrow(new IllegalStateException("Redis unavailable"))
        .doNothing()
        .when(refresh)
        .refresh(event);
    assertThatThrownBy(() -> receiver.receive(consumer, record(event)))
        .hasMessage("Redis unavailable");
    verifyNoInteractions(consumer);
    receiver.receive(consumer, record(event));
    verify(refresh, times(2)).refresh(event);
    verify(consumer).commitSync(anyMap());
  }

  @Test
  void malformedRecordIsNotSkipped() {
    assertThatThrownBy(
            () ->
                receiver.receive(
                    consumer, new ConsumerRecord<>("orders", 0, 7, "orders", "broken")))
        .isInstanceOf(RuntimeException.class);
    verifyNoInteractions(consumer, inbox);
  }
}
