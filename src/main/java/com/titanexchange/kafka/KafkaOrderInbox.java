package com.titanexchange.kafka;

import com.titanexchange.common.JsonSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class KafkaOrderInbox {
  private final KafkaOrderMapper mapper;
  private final JsonMapper json = JsonSupport.mapper();

  public KafkaOrderInbox(KafkaOrderMapper mapper) {
    this.mapper = mapper;
  }

  /** 반환 시점에 DB 커밋이 끝납니다. 그 뒤에만 Kafka offset을 확정합니다. */
  @Transactional(timeout = 5)
  public boolean receive(KafkaOrderEvent event) {
    long previous = mapper.lockCheckpoint();
    String body = json.writeValueAsString(event.result());
    Long received = mapper.receivedSequence(event.eventId());
    if (received != null) {
      if (received != event.commandSequence() || !mapper.sameBody(event.eventId(), body))
        throw new IllegalStateException("EVENT_ID_REUSED_WITH_DIFFERENT_RESULT");
      return false;
    }
    if (event.commandSequence() <= previous)
      throw new IllegalStateException("ORDER_EVENT_SEQUENCE_REVERSED");
    mapper.insertReceipt(event.eventId(), event.commandSequence(), body);
    mapper.advance(event.commandSequence());
    return true;
  }
}
