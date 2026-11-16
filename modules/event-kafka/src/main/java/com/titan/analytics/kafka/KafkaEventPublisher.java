package com.titan.analytics.kafka;

import com.titan.analytics.core.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;

/** 고객 키로 전송합니다. 거래 엔진의 orders 토픽/파티션에는 관여하지 않습니다. */
public final class KafkaEventPublisher implements EventPublisher, AutoCloseable {
  private final Producer<String, String> producer;
  private final String topic;
  private final JsonSerde<AnalyticsEvent> json = new JsonSerde<>(AnalyticsEvent.class);

  public KafkaEventPublisher(Map<String, Object> connection, String topic) {
    Map<String, Object> config = new HashMap<>(connection);
    config.put("acks", "all");
    config.put("enable.idempotence", true);
    config.put("max.block.ms", 5000);
    config.put("delivery.timeout.ms", 10000);
    config.put("request.timeout.ms", 5000);
    producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer());
    this.topic = Objects.requireNonNull(topic);
  }

  public void publish(AnalyticsEvent event) {
    try {
      producer
          .send(new ProducerRecord<>(topic, event.subject(), json.write(event)))
          .get(12, TimeUnit.SECONDS);
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Publish interrupted", error);
    } catch (ExecutionException | TimeoutException error) {
      throw new IllegalStateException("Publish unconfirmed; retry same eventId", error);
    }
  }

  public void close() {
    producer.close(Duration.ofSeconds(5));
  }
}
