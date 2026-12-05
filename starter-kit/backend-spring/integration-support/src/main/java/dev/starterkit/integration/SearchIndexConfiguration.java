package dev.starterkit.integration;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.elasticsearch.client.ClientConfiguration;
import org.springframework.data.elasticsearch.client.elc.ElasticsearchConfiguration;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "starter.integrations.search", name = "enabled", havingValue = "true")
public class SearchIndexConfiguration extends ElasticsearchConfiguration {
    private final String address;
    private final String username;
    private final String password;

    public SearchIndexConfiguration(@Value("${starter.integrations.search.address}") String address,
            @Value("${starter.integrations.search.username:}") String username,
            @Value("${starter.integrations.search.password:}") String password) {
        this.address = address;
        this.username = username;
        this.password = password;
    }

    @Override
    public ClientConfiguration clientConfiguration() {
        var client = ClientConfiguration.builder().connectedTo(address).usingSsl()
                .withConnectTimeout(Duration.ofSeconds(2)).withSocketTimeout(Duration.ofSeconds(5));
        if (!username.isBlank()) {
            client.withBasicAuth(username, password);
        }
        return client.build();
    }

    @Bean
    SearchIndex searchIndex(ElasticsearchOperations operations) {
        return new SearchIndex(operations);
    }
}
