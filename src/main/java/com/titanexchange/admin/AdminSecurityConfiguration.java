package com.titanexchange.admin;

import com.titanexchange.config.HttpsEndpoint;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;

@Configuration
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminSecurityConfiguration {
  @Bean
  @ConditionalOnMissingBean(ClientRegistrationRepository.class)
  ClientRegistrationRepository adminClients(
      @Value("${titan.admin.issuer}") String issuer,
      @Value("${titan.admin.client-id}") String clientId,
      @Value("${titan.admin.client-secret}") String secret) {
    HttpsEndpoint.issuer(issuer);
    if (clientId.isBlank() || secret.isBlank()) {
      throw new IllegalArgumentException("관리자 OIDC HTTPS issuer, client-id, client-secret이 필요합니다.");
    }
    var client =
        ClientRegistrations.fromIssuerLocation(issuer)
            .registrationId("admin")
            .clientName("관리자 로그인")
            .clientId(clientId)
            .clientSecret(secret)
            .scope("openid")
            .redirectUri("{baseUrl}/login/oauth2/code/admin")
            .build();
    return new InMemoryClientRegistrationRepository(client);
  }

  @Bean
  @Order(1)
  SecurityFilterChain adminSecurity(
      HttpSecurity http,
      AdminAuthorization access,
      AdminDeniedAudit deniedAudit,
      ClientRegistrationRepository clients)
      throws Exception {
    http.securityMatcher(
        "/admin", "/admin/**", "/oauth2/authorization/admin", "/login/oauth2/code/admin");
    http.sessionManagement(
        session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED));
    http.authorizeHttpRequests(
        rules ->
            rules
                .requestMatchers(
                    HttpMethod.GET,
                    "/admin/login",
                    "/admin/assets/**",
                    "/oauth2/authorization/admin",
                    "/login/oauth2/code/admin")
                .permitAll()
                .requestMatchers(HttpMethod.GET, "/admin", "/admin/")
                .access(access.require(null))
                .requestMatchers(
                    HttpMethod.GET, "/admin/markets", "/admin/market", "/admin/market-result")
                .access(access.require("MARKET_READ"))
                .requestMatchers(
                    HttpMethod.GET,
                    "/admin/reconciliation",
                    "/admin/reconciliation/transfer",
                    "/admin/reconciliation/bitcoin-wallet",
                    "/admin/reconciliation/bitcoin-wallet/history",
                    "/admin/reconciliation/bitcoin-wallet/opening",
                    "/admin/reconciliation/transfer-batches",
                    "/admin/reconciliation/transfer-batch",
                    "/admin/reconciliation/transfer-result",
                    "/admin/reconciliation/balance",
                    "/admin/reconciliation/balance/run",
                    "/admin/reconciliation/balance/runs",
                    "/admin/reconciliation/batches",
                    "/admin/reconciliation/batch",
                    "/admin/reconciliation/issue")
                .access(access.require("RECONCILIATION_READ"))
                .requestMatchers(HttpMethod.POST, "/admin/reconciliation/bitcoin-wallet/opening")
                .access(access.require("BITCOIN_OPENING_WRITE"))
                .requestMatchers(
                    HttpMethod.POST,
                    "/admin/reconciliation/issue/notes",
                    "/admin/reconciliation/transfer-result/notes")
                .access(access.require("RECONCILIATION_NOTE"))
                .requestMatchers(
                    HttpMethod.POST,
                    "/admin/reconciliation/balance/runs",
                    "/admin/reconciliation/transfer-batches")
                .access(access.require("RECONCILIATION_RUN"))
                .requestMatchers(
                    HttpMethod.GET,
                    "/admin/orders",
                    "/admin/engine/timings",
                    "/admin/engine/failover",
                    "/admin/kafka",
                    "/admin/kafka/retention",
                    "/admin/order-replay",
                    "/admin/financial-replay",
                    "/admin/replay/financial",
                    "/admin/financial-replay/history",
                    "/admin/financial-replay/archives",
                    "/admin/balance-decision/*",
                    "/admin/matching-replay/*",
                    "/admin/replay",
                    "/admin/replay/matching",
                    "/admin/order-replay/snapshots",
                    "/admin/order-replay/restorations",
                    "/admin/order-replay/snapshots/*/compare")
                .access(access.require("ORDER_READ"))
                .requestMatchers(
                    HttpMethod.POST,
                    "/admin/order-replay/snapshot",
                    "/admin/order-replay/snapshot/restore",
                    "/admin/replay/restore")
                .access(access.require("REPLAY_SNAPSHOT_WRITE"))
                .requestMatchers(
                    HttpMethod.POST,
                    "/admin/financial-replay/checkpoint",
                    "/admin/financial-replay/restore",
                    "/admin/financial-replay/archives/*",
                    "/admin/replay/financial/archives/*",
                    "/admin/replay/financial/checkpoint",
                    "/admin/replay/financial/restore")
                .access(access.require("FINANCIAL_RECOVERY_WRITE"))
                .requestMatchers(HttpMethod.POST, "/admin/orders/*/cancel")
                .access(access.require("ORDER_CANCEL"))
                .requestMatchers(HttpMethod.GET, "/admin/cancel-result")
                .access(access.require("ORDER_CANCEL"))
                .requestMatchers(HttpMethod.GET, "/admin/audit")
                .access(access.require("AUDIT_READ"))
                .requestMatchers(HttpMethod.POST, "/admin/markets/*/pause")
                .access(access.require("MARKET_PAUSE"))
                .requestMatchers(HttpMethod.POST, "/admin/markets/*/resume")
                .access(access.require("MARKET_RESUME"))
                .requestMatchers(
                    HttpMethod.GET, "/admin/outbox", "/admin/outbox/detail", "/admin/outbox/result")
                .access(access.require("OUTBOX_READ"))
                .requestMatchers(HttpMethod.POST, "/admin/outbox/*/retry")
                .access(access.require("OUTBOX_RETRY"))
                .requestMatchers(HttpMethod.GET, "/admin/deposits", "/admin/deposits/*")
                .access(access.require("DEPOSIT_READ"))
                .requestMatchers(HttpMethod.GET, "/admin/withdrawals", "/admin/withdrawals/*")
                .access(access.require("WITHDRAWAL_READ"))
                .requestMatchers(HttpMethod.POST, "/admin/withdrawals/*/approve")
                .access(access.require("WITHDRAWAL_APPROVE"))
                .requestMatchers(HttpMethod.POST, "/admin/withdrawals/*/reject")
                .access(access.require("WITHDRAWAL_REJECT"))
                .requestMatchers("/admin/capacity", "/admin/capacity/**")
                .access(access.require("ORDER_READ"))
                .requestMatchers("/admin/compliance", "/admin/compliance/**")
                .access(access.require("COMPLIANCE_READ"))
                .requestMatchers("/admin/ramps", "/admin/ramps/**")
                .access(access.require("RAMP_MANAGE"))
                .requestMatchers("/admin/settlements", "/admin/settlements/**")
                .access(access.require("SETTLEMENT_MANAGE"))
                .requestMatchers("/admin/partners", "/admin/partners/**")
                .access(access.require("PARTNER_MANAGE"))
                .requestMatchers(HttpMethod.GET, "/admin/analytics")
                .access(access.require("ORDER_READ"))
                .anyRequest()
                .denyAll());
    // 고객으로 로그인한 브라우저에서도 관리자 계정을 직접 선택하도록 합니다.
    var resolver =
        new org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver(
            clients, "/oauth2/authorization");
    resolver.setAuthorizationRequestCustomizer(
        builder -> builder.additionalParameters(parameters -> parameters.put("prompt", "login")));
    http.oauth2Login(
        login ->
            login
                .loginPage("/admin/login")
                .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver))
                .defaultSuccessUrl("/admin", true)
                .failureUrl("/admin/login?error"));
    http.logout(
        logout ->
            logout
                .logoutUrl("/admin/logout")
                .logoutSuccessUrl("/admin/login?logout")
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID"));
    // CSRF 기본 보호를 유지합니다. 로그아웃도 POST + CSRF 토큰이 필요합니다.
    http.exceptionHandling(
        errors ->
            errors
                .authenticationEntryPoint(new LoginUrlAuthenticationEntryPoint("/admin/login"))
                .accessDeniedHandler(
                    (request, response, error) -> {
                      deniedAudit.record(request);
                      response.setStatus(403);
                      response.setContentType("text/html;charset=UTF-8");
                      response
                          .getWriter()
                          .write(
                              "<!doctype html><html lang='ko'><meta charset='utf-8'><title>접근"
                                  + " 제한</title><h1>접근 권한이 없습니다.</h1><p>관리자 등록 상태와 메뉴 권한을"
                                  + " 확인하세요.</p><p>거래와 내 자산 조회는 고객 화면을 이용하세요.</p>"
                                  + "<a href='/trade'>고객 거래 화면</a> · "
                                  + "<a href='/admin/login'>관리자 계정으로 다시 로그인</a></html>");
                    }));
    return http.build();
  }
}
