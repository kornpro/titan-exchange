package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(
    properties = {
      "titan.admin.enabled=true",
      "titan.partner.enabled=true",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"v1\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}"
    })
class PartnerAdminDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71), PRINCIPAL = uuid(72);
  @Autowired WebApplicationContext context;

  @org.springframework.test.context.bean.override.convention.TestBean(
      name = "adminClients",
      methodName = "testAdminClients")
  ClientRegistrationRepository clients;

  MockMvc web;

  static ClientRegistrationRepository testAdminClients() {
    return AdminDatabaseTest.testAdminClients();
  }

  OidcLoginRequestPostProcessor login() {
    return oidcLogin()
        .clientRegistration(clients.findByRegistrationId("admin"))
        .idToken(t -> t.issuer("https://login.test").subject("partner-admin"));
  }

  @BeforeEach
  void admin() {
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://login.test','partner-admin')",
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'관리자')",
        ADMIN,
        PRINCIPAL);
  }

  @Test
  void managementRequiresCurrentPermissionCsrfAndShowsKeyOnlyOnce() throws Exception {
    web.perform(get("/admin/partners/ui").with(login())).andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='SUPERADMIN'",
        ADMIN);
    web.perform(get("/admin/partners/ui").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("파트너 관리")));
    var create =
        post("/admin/partners/ui/create")
            .with(login())
            .param("code", "admin-created")
            .param("limit", "100")
            .param("url", "https://localhost/hook")
            .param("key", "v1")
            .param("reason", "시험 등록");
    web.perform(create).andExpect(status().isForbidden());
    web.perform(create.with(csrf())).andExpect(status().is3xxRedirection());
    String id = sql.queryForObject("SELECT id::text FROM exchange.partners", String.class);
    String page =
        web.perform(get("/admin/partners/ui").with(login()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(page).contains("admin-created", "_csrf");
    String keyPage =
        web.perform(
                post("/admin/partners/ui/issue")
                    .with(login())
                    .with(csrf())
                    .param("partner", id)
                    .param("read", "true")
                    .param("days", "1")
                    .param("reason", "시험 키"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(keyPage).contains("API 키가 발급되었습니다");
    assertThat(count("partner_keys")).isEqualTo(1);
    assertThat(count("partner_audit")).isEqualTo(2);
    String hash = sql.queryForObject("SELECT token_hash FROM exchange.partner_keys", String.class);
    assertThat(hash).hasSize(64);
    assertThat(keyPage).doesNotContain(hash);
    web.perform(
            post("/admin/partners/ui/callback-key")
                .with(login())
                .with(csrf())
                .param("partner", id)
                .param("key", "missing")
                .param("reason", "잘못된 교체"))
        .andExpect(status().isBadRequest());
    assertThat(count("partner_audit")).isEqualTo(2);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(
            post("/admin/partners/ui/status")
                .with(login())
                .with(csrf())
                .param("partner", id)
                .param("enabled", "false")
                .param("reason", "권한 없음"))
        .andExpect(status().isForbidden());
  }
}
