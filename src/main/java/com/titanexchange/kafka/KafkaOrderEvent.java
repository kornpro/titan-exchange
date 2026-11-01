package com.titanexchange.kafka;

import com.titanexchange.trading.OrderOutcome;
import java.util.UUID;

/** eventId는 재전송해도 같고, publisherUuid는 발송 시도마다 새로 만듭니다. */
public record KafkaOrderEvent(
    int version,
    UUID eventId,
    long commandSequence,
    UUID rootUuid,
    UUID publisherUuid,
    OrderOutcome result) {
  public KafkaOrderEvent {
    if (version != 1
        || eventId == null
        || commandSequence < 1
        || rootUuid == null
        || publisherUuid == null
        || result == null
        || result.commandId() == null
        || !rootUuid.equals(result.rootUuid())) {
      throw new IllegalArgumentException("INVALID_KAFKA_ORDER_EVENT");
    }
  }
}
