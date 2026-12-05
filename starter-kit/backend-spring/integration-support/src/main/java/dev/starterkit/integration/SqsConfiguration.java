package dev.starterkit.integration;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "starter.integrations.sqs", name = "enabled", havingValue = "true")
public class SqsConfiguration {
    @Bean(destroyMethod = "close")
    SqsClient starterSqsClient(@Value("${starter.integrations.sqs.region}") String region) {
        return SqsClient.builder().region(Region.of(region))
                .httpClientBuilder(UrlConnectionHttpClient.builder().socketTimeout(Duration.ofSeconds(25)))
                .overrideConfiguration(config -> config.apiCallAttemptTimeout(Duration.ofSeconds(28))
                        .apiCallTimeout(Duration.ofSeconds(35)))
                .build();
    }

    @Bean
    SqsQueue sqsQueue(SqsClient starterSqsClient, @Value("${starter.integrations.sqs.queue-url}") String queueUrl) {
        return new SqsQueue(starterSqsClient, queueUrl);
    }
}
