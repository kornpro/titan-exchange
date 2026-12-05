package dev.starterkit.integration;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import org.apache.sshd.sftp.client.SftpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.integration.file.remote.session.Session;
import org.springframework.integration.file.remote.session.SessionFactory;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FileAndCloudAdaptersTest {
    @TempDir Path scratch;

    @Test
    void s3UsesConfiguredBucketAndStreamsUploadBodyFromFile() throws IOException {
        var s3 = mock(S3Client.class);
        Path file = Files.writeString(scratch.resolve("report.txt"), "hello");
        new S3Objects(s3, "private-bucket").upload("reports/new", file, "text/plain");
        verify(s3).putObject(org.mockito.ArgumentMatchers.<Consumer<PutObjectRequest.Builder>>argThat(config -> {
            var request = PutObjectRequest.builder().applyMutation(config).build();
            return request.bucket().equals("private-bucket") && request.key().equals("reports/new")
                    && request.contentType().equals("text/plain");
        }), argThat((RequestBody body) -> body.optionalContentLength().orElseThrow() == 5));
    }

    @Test
    void queueDoesNotAcknowledgeUntilCallerRequestsIt() {
        var sqs = mock(SqsClient.class);
        when(sqs.receiveMessage(org.mockito.ArgumentMatchers.<Consumer<ReceiveMessageRequest.Builder>>any()))
                .thenReturn(ReceiveMessageResponse.builder().messages(Message.builder().receiptHandle("receipt").build()).build());
        when(sqs.deleteMessage(org.mockito.ArgumentMatchers.<Consumer<DeleteMessageRequest.Builder>>any()))
                .thenReturn(DeleteMessageResponse.builder().build());
        var queue = new SqsQueue(sqs, "https://sqs.example/queue");
        assertEquals(List.of("receipt"), queue.receive(4, 20).stream().map(message -> message.receiptHandle()).toList());
        verify(sqs, never()).deleteMessage(org.mockito.ArgumentMatchers.<Consumer<DeleteMessageRequest.Builder>>any());
        queue.acknowledge("receipt");
        verify(sqs).deleteMessage(org.mockito.ArgumentMatchers.<Consumer<DeleteMessageRequest.Builder>>argThat(config -> {
            var request = DeleteMessageRequest.builder().applyMutation(config).build();
            return request.receiptHandle().equals("receipt") && request.queueUrl().endsWith("/queue");
        }));
        assertThrows(IllegalArgumentException.class, () -> queue.receive(11, 20));
    }

    @Test
    void snsReturnsProviderMessageIdForConfiguredTopic() {
        var sns = mock(SnsClient.class);
        when(sns.publish(org.mockito.ArgumentMatchers.<Consumer<PublishRequest.Builder>>any()))
                .thenReturn(PublishResponse.builder().messageId("message-1").build());
        assertEquals("message-1", new SnsPublisher(sns, "arn:test").publish("receipt-ready"));
        verify(sns).publish(org.mockito.ArgumentMatchers.<Consumer<PublishRequest.Builder>>argThat(config -> {
            var request = PublishRequest.builder().applyMutation(config).build();
            return request.topicArn().equals("arn:test") && request.message().equals("receipt-ready");
        }));
    }

    @Test
    void sftpWritesTemporaryFileThenRenamesAndClosesSession() throws IOException {
        @SuppressWarnings("unchecked") SessionFactory<SftpClient.DirEntry> factory = mock(SessionFactory.class);
        @SuppressWarnings("unchecked") Session<SftpClient.DirEntry> session = mock(Session.class);
        when(factory.getSession()).thenReturn(session);
        var input = new ByteArrayInputStream(new byte[]{1});
        new SftpFiles(factory).upload(input, "out/report.csv");
        var order = inOrder(session);
        order.verify(session).write(same(input), startsWith("out/report.csv.upload-"));
        order.verify(session).rename(startsWith("out/report.csv.upload-"), eq("out/report.csv"));
        order.verify(session).close();
    }
}
