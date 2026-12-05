package dev.starterkit.integration;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import dev.starterkit.core.runtime.RequestIds;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Publish a text message and report broker rejection or an unroutable message as failure. */
@Component
@ConditionalOnProperty(prefix = "starter.integrations.rabbit", name = "enabled", havingValue = "true")
public class RabbitPublisher {
    private final RabbitTemplate rabbit;

    public RabbitPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    public CompletableFuture<Void> publish(String exchange, String routingKey, String payload) {
        CorrelationData correlation = new CorrelationData(UUID.randomUUID().toString());
        rabbit.convertAndSend(exchange, routingKey, payload, message -> {
            RequestIds.current().ifPresent(id -> message.getMessageProperties().setHeader(RequestIds.HEADER, id));
            return message;
        }, correlation);
        return correlation.getFuture().thenAccept(confirm -> {
            if (!confirm.ack() || correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ rejected or could not route the message");
            }
        });
    }
}
