package com.titanexchange.kafka;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class KafkaOrderReceiver {
  private static final Logger log = LoggerFactory.getLogger(KafkaOrderReceiver.class);
  private final KafkaOrderInbox inbox;
  private final KafkaMarketRefresh marketRefresh;
  private final JsonMapper json = JsonMapper.builder().build();

  public KafkaOrderReceiver(KafkaOrderInbox inbox, KafkaMarketRefresh marketRefresh) {
    this.inbox = inbox;
    this.marketRefresh = marketRefresh;
  }

  public void receive(Consumer<String, String> consumer, ConsumerRecord<String, String> record) {
    if (record.partition() != 0 || !"orders".equals(record.key()))
      throw new IllegalArgumentException("UNEXPECTED_ORDER_STREAM");
    var event = json.readValue(record.value(), KafkaOrderEvent.class);
    try (MdcScope ignored =
        MdcScope.open(TraceContext.childOf(event.rootUuid(), event.publisherUuid()))) {
      log.info(
          "KAFKA_RECEIVE_STARTED event_id={} command_sequence={}",
          event.eventId(),
          event.commandSequence());
      try {
        boolean inserted = inbox.receive(event);
        // DB 중복 수신이어도 Redis 갱신은 재시도해야 합니다.
        marketRefresh.refresh(event);
        // poll이 여러 건을 가져와도 지금 처리한 한 건까지만 확정합니다.
        consumer.commitSync(
            Map.of(
                new TopicPartition(record.topic(), record.partition()),
                new OffsetAndMetadata(record.offset() + 1)));
        log.info("KAFKA_RECEIVE_COMMITTED event_id={} duplicate={}", event.eventId(), !inserted);
      } catch (RuntimeException error) {
        log.warn(
            "KAFKA_RECEIVE_RETRY_REQUIRED event_id={} type={}",
            event.eventId(),
            error.getClass().getSimpleName());
        throw error;
      }
    }
  }
}
