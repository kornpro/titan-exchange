package com.titanexchange.kafka;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.common.KafkaTransport;
import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.trading.OrderOutcome;
import java.sql.SQLException;
import java.util.UUID;
import org.apache.kafka.clients.producer.Producer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class KafkaOrderPublisher {
  private static final Logger log = LoggerFactory.getLogger(KafkaOrderPublisher.class);
  private final KafkaOrderMapper mapper;
  private final KafkaOrderClients clients;
  private final JsonMapper json = JsonSupport.mapper();

  public KafkaOrderPublisher(KafkaOrderMapper mapper, KafkaOrderClients clients) {
    this.mapper = mapper;
    this.clients = clients;
  }

  /** 실패하면 이 세션을 닫고 같은 맨 앞 항목부터 다시 시작합니다. */
  public boolean publishOne(Producer<String, String> producer, KafkaPublisherLease lease)
      throws SQLException {
    var pending = mapper.head();
    if (pending == null) return false;
    var trace = TraceContext.childOf(pending.rootUuid(), pending.parentUuid());
    try (MdcScope ignored = MdcScope.open(trace)) {
      log.info(
          "KAFKA_PUBLISH_STARTED event_id={} command_sequence={}",
          pending.eventId(),
          pending.commandSequence());
      try {
        lease.attempted(pending.eventId(), UUID.fromString(trace.uuid()));
        var result = json.readValue(pending.body(), OrderOutcome.class);
        var event =
            new KafkaOrderEvent(
                1,
                pending.eventId(),
                pending.commandSequence(),
                pending.rootUuid(),
                UUID.fromString(trace.uuid()),
                result);
        producer.beginTransaction();
        KafkaTransport.send(producer, clients.topic(), 0, "orders", json.writeValueAsString(event));
        // commitTransaction은 발송 결과까지 기다립니다. 성공 확인 전 DB 완료를 찍지 않습니다.
        producer.commitTransaction();
        lease.delivered(pending.eventId());
        log.info(
            "KAFKA_PUBLISH_COMMITTED event_id={} command_sequence={}",
            pending.eventId(),
            pending.commandSequence());
        return true;
      } catch (SQLException | RuntimeException error) {
        log.warn(
            "KAFKA_PUBLISH_RESULT_UNKNOWN event_id={} type={}",
            pending.eventId(),
            error.getClass().getSimpleName());
        throw error;
      }
    }
  }
}
