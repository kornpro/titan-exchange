package dev.starterkit.integration;

import software.amazon.awssdk.services.sns.SnsClient;

/** Publish to a configured standard SNS topic and return the provider's message ID. */
public class SnsPublisher {
    private final SnsClient sns;
    private final String topicArn;

    public SnsPublisher(SnsClient sns, String topicArn) {
        if (topicArn.isBlank()) {
            throw new IllegalArgumentException("SNS topic ARN must be configured");
        }
        this.sns = sns;
        this.topicArn = topicArn;
    }

    public String publish(String payload) {
        return sns.publish(request -> request.topicArn(topicArn).message(payload)).messageId();
    }
}
