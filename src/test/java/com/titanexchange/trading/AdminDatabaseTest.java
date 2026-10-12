package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.matching.Side;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = "titan.admin.enabled=true")
class AdminDatabaseTest extends TradingDatabaseSupport {
  private static final UUID ADMIN = uuid(71);
  private static final UUID PRINCIPAL = uuid(72);
  @Autowired WebApplicationContext context;

  @org.springframework.test.context.bean.override.convention.TestBean(
      name = "adminClients",
      methodName = "testAdminClients")
  ClientRegistrationRepository clients;

  MockMvc web;

  static ClientRegistrationRepository testAdminClients() {
    var client =
        ClientRegistration.withRegistrationId("admin")
            .clientId("admin-test")
            .clientSecret("test-only")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/admin")
            .scope("openid")
            .authorizationUri("https://login.test/authorize")
            .tokenUri("https://login.test/token")
            .jwkSetUri("https://login.test/keys")
            .issuerUri("https://login.test")
            .build();
    return new InMemoryClientRegistrationRepository(client);
  }

  @BeforeEach
  void admin() {
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','https://login.test','operator')",
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'운영 담당자')",
        ADMIN,
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='VIEWER'",
        ADMIN);
  }

  OidcLoginRequestPostProcessor login() {
    return oidcLogin()
        .clientRegistration(clients.findByRegistrationId("admin"))
        .idToken(token -> token.issuer("https://login.test").subject("operator"));
  }

  @Test
  void loginAndAuthorizationRedirectUseOnlyAdminProvider() throws Exception {
    web.perform(get("/admin"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/admin/login"));
    web.perform(get("/admin/login"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("인증 서버로 이동")));
    web.perform(get("/oauth2/authorization/admin"))
        .andExpect(status().is3xxRedirection())
        .andExpect(
            header()
                .string(
                    "Location", org.hamcrest.Matchers.startsWith("https://login.test/authorize?")));
  }

  @Test
  void enabledAdminSeesMenusAndMarketPage() throws Exception {
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("운영 담당자")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("주문 찾기")));
    web.perform(get("/admin/markets").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("TBASE-TQUOTE")));
    web.perform(get("/admin/markets").param("cursor", "TBASE-TQUOTE").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("조회 결과가 없습니다")));
    web.perform(get("/admin/markets").param("size", "201").with(login()))
        .andExpect(status().isBadRequest());
  }

  @Test
  void revokedRoleAndDisabledIdentityTakeEffectOnNextRequest() throws Exception {
    var first = web.perform(get("/admin").with(login())).andExpect(status().isOk()).andReturn();
    var session = (org.springframework.mock.web.MockHttpSession) first.getRequest().getSession();
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/markets").session(session)).andExpect(status().isForbidden());
    web.perform(get("/admin").session(session))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("시장 보기"))));
    sql.update("UPDATE exchange.admins SET enabled=false WHERE id=?", ADMIN);
    web.perform(get("/admin").session(session)).andExpect(status().isForbidden());
    sql.update("UPDATE exchange.admins SET enabled=true WHERE id=?", ADMIN);
    sql.update("UPDATE exchange.principals SET enabled=false WHERE id=?", PRINCIPAL);
    web.perform(get("/admin").session(session)).andExpect(status().isForbidden());
  }

  @Test
  void jwtCustomerUnknownOidcAndUnimplementedRoutesAreRejected() throws Exception {
    web.perform(get("/admin").with(jwt())).andExpect(status().isForbidden());
    web.perform(
            get("/admin")
                .with(
                    oidcLogin()
                        .clientRegistration(clients.findByRegistrationId("admin"))
                        .idToken(token -> token.issuer("https://login.test").subject("unknown"))))
        .andExpect(status().isForbidden());
    web.perform(get("/admin/api/outbox").with(login())).andExpect(status().isForbidden());
    web.perform(post("/admin/orders/anything/cancel").with(login()).with(csrf()))
        .andExpect(status().isForbidden());
    web.perform(get("/v1/balances").with(login())).andExpect(status().isForbidden());
  }

  @Test
  void orderLookupShowsQuantitiesAndBothTraceIdsWithoutMutatingOrder() throws Exception {
    var placed = place(BUYER_ACTOR, "admin-inspect", Side.BUY, "100", "1");
    String html =
        web.perform(
                get("/admin/orders").param("orderId", placed.orderId().toString()).with(login()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    assertThat(html).contains(placed.orderId().toString(), "TBASE-TQUOTE", "생성 요청 UUID");
    assertThat(html)
        .contains(
            sql.queryForObject(
                "SELECT root_uuid::text FROM exchange.commands WHERE id=?",
                String.class,
                placed.commandId()));
    balance(BUYER, "TQUOTE", "900", "100");
    var matched = place(SELLER_ACTOR, "admin-match", Side.SELL, "100", "0.25");
    assertThat(matched.rootUuid()).isNotEqualTo(placed.rootUuid());
    web.perform(get("/admin/orders").param("orderId", placed.orderId().toString()).with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString(placed.rootUuid().toString())))
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString(matched.rootUuid().toString())))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("PARTIALLY_FILLED")));
    assertLedgerAndReservations();
    web.perform(get("/admin/orders").param("orderId", uuid(999).toString()).with(login()))
        .andExpect(status().isNotFound());
    web.perform(get("/admin/orders").param("orderId", "bad-id").with(login()))
        .andExpect(status().isBadRequest());
    web.perform(get("/admin/orders").with(login())).andExpect(status().isOk());
  }

  @Test
  void logoutRequiresCsrfAndEscapesDisplayNames() throws Exception {
    sql.update(
        "UPDATE exchange.admins SET display_name='<script>alert(1)</script>' WHERE id=?", ADMIN);
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<script>alert"))));
    web.perform(post("/admin/logout").with(login())).andExpect(status().isForbidden());
    web.perform(post("/admin/logout").with(login()).with(csrf()))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/admin/login?logout"));
  }
}
