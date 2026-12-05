package dev.starterkit.integration;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import dev.starterkit.core.runtime.RequestIds;
import org.apache.kafka.clients.producer.ProducerRecord;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

/** Publish UTF-8 text keyed by the application's partitioning key. Observe the returned future. */
@Component
@ConditionalOnProperty(prefix = "starter.integrations.kafka", name = "enabled", havingValue = "true")
public class KafkaPublisher {
    private final KafkaTemplate<String, String> kafka;

    public KafkaPublisher(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    public CompletableFuture<SendResult<String, String>> publish(String topic, String key, String payload) {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, payload);
        RequestIds.current().ifPresent(id -> record.headers().add(RequestIds.HEADER, id.getBytes(StandardCharsets.UTF_8)));
        return kafka.send(record);
    }
}
