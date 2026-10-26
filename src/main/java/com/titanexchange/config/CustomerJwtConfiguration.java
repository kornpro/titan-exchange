package com.titanexchange.config;

import com.titanexchange.alert.JwksFailureMonitor;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.client.RestTemplate;

@Configuration
@ConditionalOnProperty(name = "titan.security.enabled", havingValue = "true")
public class CustomerJwtConfiguration {
  @Bean
  JwksFailureMonitor jwksFailureMonitor() {
    return new JwksFailureMonitor(Clock.systemUTC());
  }

  @Bean(destroyMethod = "close")
  HttpClient customerJwksHttpClient() {
    return HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  @Bean
  @ConditionalOnMissingBean(JwtDecoder.class)
  JwtDecoder customerJwtDecoder(
      @Qualifier("customerJwksHttpClient") HttpClient client,
      JwksFailureMonitor monitor,
      @Value("${titan.security.issuer}") String issuer,
      @Value("${titan.security.jwk-set-uri}") String jwks,
      @Value("${titan.security.audience}") String audience) {
    HttpsEndpoint.issuer(issuer);
    HttpsEndpoint.require(jwks);
    // Nimbus가 받는 RestOperations 어댑터에 연결·응답 대기 제한을 명시합니다.
    var factory = new JdkClientHttpRequestFactory(client);
    factory.setReadTimeout(Duration.ofSeconds(3));
    var rest = new RestTemplate(factory);
    rest.getInterceptors().add(new JwksRequestLoggingInterceptor(monitor));
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).restOperations(rest).build();
    decoder.setJwtValidator(validator(issuer, audience));
    return decoder;
  }

  public static OAuth2TokenValidator<Jwt> validator(String issuer, String audience) {
    if (issuer.isBlank() || audience.isBlank())
      throw new IllegalArgumentException("JWT 발급자와 대상 설정이 필요합니다.");
    OAuth2TokenValidator<Jwt> claims =
        jwt -> {
          if (jwt.getExpiresAt() == null
              || jwt.getSubject() == null
              || jwt.getSubject().isBlank()
              || jwt.getSubject().length() > 200
              || jwt.getAudience() == null
              || !jwt.getAudience().contains(audience)) {
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
          }
          return OAuth2TokenValidatorResult.success();
        };
    return new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(issuer), claims);
  }
}
