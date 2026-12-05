package dev.starterkit.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "starter.integrations.http", name = "enabled", havingValue = "true")
public class PartnerHttpConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    HttpClient starterPartnerTransport() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Bean
    PartnerHttpClient partnerHttpClient(
            @Value("${starter.integrations.http.base-url}") URI baseUrl,
            @Value("${starter.integrations.http.oauth-registration:}") String registration,
            HttpClient starterPartnerTransport, ObjectProvider<ClientRegistrationRepository> registrations) {
        if (!"https".equals(baseUrl.getScheme()) || baseUrl.getHost() == null || baseUrl.getRawUserInfo() != null
                || baseUrl.getRawQuery() != null || baseUrl.getRawFragment() != null
                || !baseUrl.getPath().isEmpty() && !baseUrl.getPath().equals("/")) {
            throw new IllegalArgumentException("Set the partner HTTP base URL to an HTTPS origin");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(starterPartnerTransport);
        factory.setReadTimeout(Duration.ofSeconds(5));
        RestClient.Builder client = RestClient.builder()
                .baseUrl(baseUrl.toString())
                .requestFactory(factory)
                .requestInterceptor(new PartnerRequestTrace())
                .defaultStatusHandler(HttpStatusCode::is3xxRedirection, (request, response) -> {
                    throw new IllegalStateException("Unexpected partner redirect");
                });
        if (!registration.isBlank()) {
            client.requestInterceptor(OAuthPartnerAuth.interceptor(registrations.getObject(), registration, factory));
        }
        return new PartnerHttpClient(client.build());
    }
}
