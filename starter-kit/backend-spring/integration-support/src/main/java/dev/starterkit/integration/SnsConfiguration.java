package dev.starterkit.integration;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "starter.integrations.sns", name = "enabled", havingValue = "true")
public class SnsConfiguration {
    @Bean(destroyMethod = "close")
    SnsClient starterSnsClient(@Value("${starter.integrations.sns.region}") String region) {
        return SnsClient.builder().region(Region.of(region)).overrideConfiguration(config -> config
                .apiCallAttemptTimeout(Duration.ofSeconds(5)).apiCallTimeout(Duration.ofSeconds(12))).build();
    }

    @Bean
    SnsPublisher snsPublisher(SnsClient starterSnsClient, @Value("${starter.integrations.sns.topic-arn}") String arn) {
        return new SnsPublisher(starterSnsClient, arn);
    }
}
