package com.titanexchange.partner;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@Configuration
@ConditionalOnProperty(name = "titan.partner.enabled", havingValue = "true")
public class PartnerSecurityConfiguration {
  @Bean
  @Order(0)
  SecurityFilterChain partnerSecurity(HttpSecurity http, PartnerMapper mapper) throws Exception {
    http.securityMatcher("/partner/v1/**")
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .requestCache(c -> c.disable())
        .csrf(c -> c.disable())
        .addFilterBefore(new PartnerApiFilter(mapper), AnonymousAuthenticationFilter.class)
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(HttpMethod.GET, "/partner/v1/**")
                    .hasAuthority("PARTNER_READ")
                    .requestMatchers(
                        HttpMethod.POST, "/partner/v1/orders", "/partner/v1/orders/*/cancel")
                    .hasAuthority("PARTNER_WRITE")
                    .requestMatchers(
                        HttpMethod.POST,
                        "/partner/v1/settlements",
                        "/partner/v1/settlements/*/cancel")
                    .hasAuthority("PARTNER_SETTLE")
                    .requestMatchers(
                        HttpMethod.POST,
                        "/partner/v1/ramps/quotes",
                        "/partner/v1/ramps/*/accept",
                        "/partner/v1/ramps/*/cancel")
                    .hasAuthority("PARTNER_RAMP")
                    .anyRequest()
                    .denyAll());
    return http.build();
  }
}
