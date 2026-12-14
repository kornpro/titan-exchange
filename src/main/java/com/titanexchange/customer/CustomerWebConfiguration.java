package com.titanexchange.customer;

import com.titanexchange.config.HttpsEndpoint;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@ConditionalOnProperty(name = "titan.customer-web.enabled", havingValue = "true")
public class CustomerWebConfiguration {
  @Bean
  CustomerWebIdentity customerWebIdentity(
      @Value("${titan.customer-web.issuer}") String issuer,
      @Value("${titan.customer-web.client-id}") String clientId,
      @Value("${titan.customer-web.client-secret}") String secret,
      JwtDecoder decoder) {
    HttpsEndpoint.issuer(issuer);
    if (clientId.isBlank() || secret.isBlank())
      throw new IllegalArgumentException("고객 로그인 설정이 필요합니다.");
    var client =
        ClientRegistrations.fromIssuerLocation(issuer)
            .registrationId("customer")
            .clientId(clientId)
            .clientSecret(secret)
            .scope(
                "openid",
                "orders:read",
                "orders:write",
                "balances:read",
                "deposits:read",
                "deposits:write",
                "withdrawals:read",
                "withdrawals:write")
            .redirectUri("{baseUrl}/login/oauth2/code/customer")
            .build();
    var clients = new InMemoryClientRegistrationRepository(client);
    return new CustomerWebIdentity(
        clients, new InMemoryOAuth2AuthorizedClientService(clients), decoder);
  }

  @Bean
  @Order(0)
  SecurityFilterChain customerWebSecurity(HttpSecurity http, CustomerWebIdentity identity)
      throws Exception {
    http.securityMatcher(
        "/trade", "/trade/**", "/oauth2/authorization/customer", "/login/oauth2/code/customer");
    http.authorizeHttpRequests(
        r ->
            r.requestMatchers(
                    "/trade",
                    "/trade/login",
                    "/trade/assets/**",
                    "/oauth2/authorization/customer",
                    "/login/oauth2/code/customer")
                .permitAll()
                .anyRequest()
                .authenticated());
    var resolver =
        new org.springframework.security.oauth2.client.web
            .DefaultOAuth2AuthorizationRequestResolver(identity.clients(), "/oauth2/authorization");
    resolver.setAuthorizationRequestCustomizer(
        builder ->
            builder.additionalParameters(
                parameters -> {
                  parameters.put("prompt", "login");
                  parameters.put("max_age", "0");
                }));
    http.oauth2Login(
        login ->
            login
                .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver))
                .clientRegistrationRepository(identity.clients())
                .authorizedClientService(identity.authorizations())
                .defaultSuccessUrl("/trade", false)
                .failureUrl("/trade/login?error"));
    // 보안 화면을 직접 열면 로그인 후 원래 화면으로 돌아옵니다.
    // JSON API와 변경 요청은 저장하거나 재실행하지 않습니다.
    var requests = new org.springframework.security.web.savedrequest.HttpSessionRequestCache();
    // 관리자 체인과 기본 저장 키를 공유하면 고객 로그인 후 /admin으로 이동할 수 있습니다.
    requests.setSessionAttrName("TITAN_CUSTOMER_SAVED_REQUEST");
    requests.setRequestMatcher(
        request ->
            "GET".equals(request.getMethod())
                && "/trade/security".equals(request.getServletPath()));
    http.requestCache(cache -> cache.requestCache(requests));
    http.exceptionHandling(
        e ->
            e.authenticationEntryPoint(
                (request, response, error) -> {
                  if ("GET".equals(request.getMethod())
                      && "/trade/security".equals(request.getServletPath())) {
                    response.sendRedirect("/oauth2/authorization/customer");
                  } else {
                    response.setStatus(401);
                  }
                }));
    http.exceptionHandling(
        e -> e.accessDeniedHandler((request, response, error) -> response.setStatus(403)));
    http.logout(
        l ->
            l.logoutUrl("/trade/logout")
                .logoutSuccessUrl("/trade")
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID"));
    // 세션 인증의 주문·취소·로그아웃에는 CSRF 보호를 그대로 적용합니다.
    return http.build();
  }
}
