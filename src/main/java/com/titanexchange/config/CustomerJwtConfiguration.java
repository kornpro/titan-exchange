package com.titanexchange.config;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;

@Configuration
@ConditionalOnProperty(name = "titan.security.enabled", havingValue = "true")
public class CustomerJwtConfiguration {
  @Bean
  @ConditionalOnMissingBean(JwtDecoder.class)
  JwtDecoder customerJwtDecoder(
      @Value("${titan.security.issuer}") String issuer,
      @Value("${titan.security.jwk-set-uri}") String jwks,
      @Value("${titan.security.audience}") String audience) {
    requireHttps(issuer);
    requireHttps(jwks);
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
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

  private static void requireHttps(String value) {
    URI uri = URI.create(value);
    if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null)
      throw new IllegalArgumentException("인증 서버 주소는 HTTPS여야 합니다.");
  }
}
