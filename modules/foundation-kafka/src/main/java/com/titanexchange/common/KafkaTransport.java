package com.titanexchange.common;

import java.util.Map;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;

/** 통신 수단만 공유합니다. 트랜잭션 시작/확정과 DB 완료 순서는 업무 코드에 남깁니다. */
public final class KafkaTransport {
  private KafkaTransport() {}

  public static KafkaProducer<String, String> producer(Map<String, Object> settings) {
    return new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer());
  }

  public static KafkaConsumer<String, String> consumer(Map<String, Object> settings) {
    return new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer());
  }

  public static java.util.concurrent.Future<RecordMetadata> send(
      Producer<String, String> producer, String topic, int partition, String key, String body) {
    return producer.send(new ProducerRecord<>(topic, partition, key, body));
  }

  public static void commitProcessed(
      Consumer<String, String> consumer, ConsumerRecord<String, String> record) {
    consumer.commitSync(
        Map.of(
            new TopicPartition(record.topic(), record.partition()),
            new OffsetAndMetadata(record.offset() + 1)));
  }
}
