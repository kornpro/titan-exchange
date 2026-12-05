package dev.starterkit.integration;

import java.util.List;

import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;

/** Standard SQS queue. Acknowledge a message after durable processing succeeds. */
public class SqsQueue {
    private final SqsClient sqs;
    private final String queueUrl;

    public SqsQueue(SqsClient sqs, String queueUrl) {
        if (queueUrl.isBlank()) {
            throw new IllegalArgumentException("SQS queue URL must be configured");
        }
        this.sqs = sqs;
        this.queueUrl = queueUrl;
    }

    public String send(String body) {
        return sqs.sendMessage(request -> request.queueUrl(queueUrl).messageBody(body)).messageId();
    }

    public List<Message> receive(int maxMessages, int waitSeconds) {
        if (maxMessages < 1 || maxMessages > 10 || waitSeconds < 0 || waitSeconds > 20) {
            throw new IllegalArgumentException("SQS expects 1–10 messages and 0–20 wait seconds");
        }
        return sqs.receiveMessage(request -> request.queueUrl(queueUrl)
                .maxNumberOfMessages(maxMessages).waitTimeSeconds(waitSeconds)).messages();
    }

    public void acknowledge(String receiptHandle) {
        sqs.deleteMessage(request -> request.queueUrl(queueUrl).receiptHandle(receiptHandle));
    }
}
