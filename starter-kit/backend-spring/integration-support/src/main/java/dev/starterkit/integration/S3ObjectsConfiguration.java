package dev.starterkit.integration;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "starter.integrations.s3", name = "enabled", havingValue = "true")
public class S3ObjectsConfiguration {
    @Bean(destroyMethod = "close")
    S3Client starterS3Client(@Value("${starter.integrations.s3.region}") String region) {
        return S3Client.builder().region(Region.of(region)).overrideConfiguration(config -> config
                .apiCallAttemptTimeout(Duration.ofSeconds(15))
                .apiCallTimeout(Duration.ofSeconds(45))).build();
    }

    @Bean
    S3Objects s3Objects(S3Client starterS3Client, @Value("${starter.integrations.s3.bucket}") String bucket) {
        return new S3Objects(starterS3Client, bucket);
    }
}
