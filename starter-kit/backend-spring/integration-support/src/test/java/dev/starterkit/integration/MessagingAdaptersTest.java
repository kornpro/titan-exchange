package dev.starterkit.integration;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import dev.starterkit.core.runtime.RequestIds;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MessagingAdaptersTest {
    @Test
    void redisWritesValueAndTtlInOneCall() {
        var template = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(values);
        var cache = new RedisCache(template);
        cache.put("cache:item", "payload", Duration.ofSeconds(3));
        verify(values).set("cache:item", "payload", Duration.ofSeconds(3));
        assertTrue(cache.get("cache:missing").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> cache.put("cache:item", "payload", Duration.ZERO));
    }

    @Test
    void kafkaPreservesPartitionKeyAndDeliveryFailure() {
        @SuppressWarnings("unchecked") KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        var failed = new CompletableFuture<SendResult<String, String>>();
        when(template.send(org.mockito.ArgumentMatchers.<ProducerRecord<String, String>>any())).thenReturn(failed);
        CompletableFuture<SendResult<String, String>> result;
        try (var scope = RequestIds.open("order-trace")) {
            result = new KafkaPublisher(template).publish("jobs", "job-1", "created");
        }
        verify(template).send(org.mockito.ArgumentMatchers.<ProducerRecord<String, String>>argThat(record -> record.topic().equals("jobs") && record.key().equals("job-1")
                && record.value().equals("created") && new String(record.headers().lastHeader(RequestIds.HEADER).value(),
                        StandardCharsets.UTF_8).equals("order-trace")));
        assertSame(failed, result);
        failed.completeExceptionally(new IllegalStateException("broker unavailable"));
        assertTrue(result.isCompletedExceptionally());
    }

    @Test
    void rabbitRequiresAConfirmAndSuccessfulRouting() {
        var template = mock(RabbitTemplate.class);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(4);
            correlation.setReturned(new ReturnedMessage(new Message(new byte[0], new MessageProperties()),
                    312, "NO_ROUTE", "tasks", "missing"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(template).convertAndSend(eq("tasks"), eq("missing"), eq("created"), any(MessagePostProcessor.class), any(CorrelationData.class));
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(4);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(template).convertAndSend(eq("tasks"), eq("valid"), eq("created"), any(MessagePostProcessor.class), any(CorrelationData.class));

        var publisher = new RabbitPublisher(template);
        assertTrue(publisher.publish("tasks", "missing", "created").isCompletedExceptionally());
        assertNull(publisher.publish("tasks", "valid", "created").join());
    }

    @Test
    void smtpBuildsAPlainTextMessage() {
        var sender = mock(JavaMailSender.class);
        new SmtpNotifier(sender).send("from@example.com", "to@example.com", "Receipt", "Paid");
        verify(sender).send(argThat((SimpleMailMessage message) -> message.getFrom().equals("from@example.com")
                && message.getTo()[0].equals("to@example.com") && message.getSubject().equals("Receipt")
                && message.getText().equals("Paid")));
    }
}
