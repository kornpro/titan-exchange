package com.titanexchange.kafka;

import java.util.Map;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class KafkaOrderClients {
  private final String bootstrap;
  private final String topic;
  private final String transactionalId;
  private final String group;

  public KafkaOrderClients(
      @Value("${titan.kafka.bootstrap-servers}") String bootstrap,
      @Value("${titan.kafka.topic}") String topic,
      @Value("${titan.kafka.transactional-id}") String transactionalId,
      @Value("${titan.kafka.group-id}") String group) {
    this.bootstrap = bootstrap;
    this.topic = topic;
    this.transactionalId = transactionalId;
    this.group = group;
  }

  public String topic() {
    return topic;
  }

  public KafkaProducer<String, String> producer() {
    // 같은 DB/순서 스트림의 재시작은 같은 ID를 써야 이전 발행자를 fencing할 수 있습니다.
    return new KafkaProducer<>(
        Map.of(
            "bootstrap.servers",
            bootstrap,
            "transactional.id",
            transactionalId,
            "acks",
            "all",
            "enable.idempotence",
            true,
            "max.in.flight.requests.per.connection",
            1,
            "max.block.ms",
            5000,
            "request.timeout.ms",
            2000,
            "delivery.timeout.ms",
            4000,
            "transaction.timeout.ms",
            10000,
            "linger.ms",
            0),
        new StringSerializer(),
        new StringSerializer());
  }

  public KafkaConsumer<String, String> consumer() {
    return new KafkaConsumer<>(
        Map.of(
            "bootstrap.servers",
            bootstrap,
            "group.id",
            group,
            "allow.auto.create.topics",
            false,
            "enable.auto.commit",
            false,
            "isolation.level",
            "read_committed",
            "auto.offset.reset",
            "earliest",
            "max.poll.records",
            20,
            "default.api.timeout.ms",
            5000),
        new StringDeserializer(),
        new StringDeserializer());
  }
}
