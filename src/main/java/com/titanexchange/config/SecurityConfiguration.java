package com.titanexchange.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfiguration {
  @Bean
  org.springframework.security.core.userdetails.UserDetailsService userDetailsService() {
    return username -> {
      throw new org.springframework.security.core.userdetails.UsernameNotFoundException(
          "Password login is not configured");
    };
  }

  @Bean
  @org.springframework.core.annotation.Order(2)
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      @Value("${titan.security.enabled:false}") boolean enabled,
      ObjectProvider<JwtDecoder> decoders)
      throws Exception {
    http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    http.requestCache(cache -> cache.disable());
    http.authorizeHttpRequests(
        authorize -> {
          authorize
              .requestMatchers(
                  HttpMethod.GET,
                  "/v1/markets",
                  "/v1/markets/*/snapshot",
                  "/actuator/health",
                  "/actuator/health/readiness",
                  "/actuator/health/liveness")
              .permitAll();
          if (enabled) {
            authorize
                .requestMatchers(HttpMethod.POST, "/v1/withdrawals", "/v1/withdrawals/*/cancel")
                .hasAuthority("SCOPE_withdrawals:write");
            authorize
                .requestMatchers(
                    HttpMethod.GET,
                    "/v1/withdrawals",
                    "/v1/withdrawals/*",
                    "/v1/withdrawals/results/*")
                .hasAuthority("SCOPE_withdrawals:read");
            authorize
                .requestMatchers(HttpMethod.GET, "/v1/deposits", "/v1/deposits/*")
                .hasAuthority("SCOPE_deposits:read");
            authorize
                .requestMatchers(HttpMethod.GET, "/v1/balances")
                .hasAuthority("SCOPE_balances:read");
            authorize
                .requestMatchers(HttpMethod.POST, "/v1/orders", "/v1/orders/*/cancel")
                .hasAuthority("SCOPE_orders:write");
            authorize
                .requestMatchers(
                    HttpMethod.GET,
                    "/v1/orders",
                    "/v1/trades",
                    "/v1/orders/*",
                    "/v1/commands/by-request-id/*")
                .hasAuthority("SCOPE_orders:read");
          }
          authorize.anyRequest().denyAll();
        });
    if (enabled) {
      // 고객 API는 Authorization Bearer만 사용합니다. 쿠키·세션 로그인은 없습니다.
      http.csrf(csrf -> csrf.ignoringRequestMatchers("/v1/**"));
      http.oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(decoders.getObject())));
    }
    return http.build();
  }
}
