package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.partner.PartnerManagementService;
import com.titanexchange.settlement.*;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(
    properties = {
      "titan.admin.enabled=true",
      "titan.partner.enabled=true",
      "titan.settlement.enabled=true",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"local\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}",
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050"
    })
class SettlementAdminDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71), ACTOR = uuid(72);
  @Autowired WebApplicationContext context;
  @Autowired PartnerManagementService partners;
  @Autowired SettlementService settlements;
  @Autowired TradingEngine engine;

  @org.springframework.test.context.bean.override.convention.TestBean(
      name = "adminClients",
      methodName = "testAdminClients")
  ClientRegistrationRepository clients;

  static ClientRegistrationRepository testAdminClients() {
    return AdminDatabaseTest.testAdminClients();
  }

  MockMvc web;

  OidcLoginRequestPostProcessor login() {
    return oidcLogin()
        .clientRegistration(clients.findByRegistrationId("admin"))
        .idToken(t -> t.issuer("https://login.test").subject("settlement-admin"));
  }

  @BeforeEach
  void setup() {
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://login.test','settlement-admin')",
        ACTOR);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'관리자')",
        ADMIN,
        ACTOR);
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  @Test
  void managementRequiresCurrentPermissionAndCsrfAndRendersActualObligations() throws Exception {
    web.perform(get("/admin/settlements/ui").with(login())).andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='SUPERADMIN'",
        ADMIN);
    var company = partners.create(ADMIN, "ui-company", 60, "https://localhost/hook", "local", "시험");
    web.perform(post("/admin/settlements/ui/policy").with(login()))
        .andExpect(status().isForbidden());
    web.perform(
            post("/admin/settlements/ui/policy")
                .with(login())
                .with(csrf())
                .param("partner", company.partnerId().toString())
                .param("asset", "TQUOTE")
                .param("beneficiary", "sim-ui")
                .param("fee", "1")
                .param("minimum", "1")
                .param("maximum", "1000")
                .param("zone", "UTC")
                .param("cutoff", "23:59:59")
                .param("enabled", "true")
                .param("reason", "화면 계약"))
        .andExpect(status().is3xxRedirection());
    assertThat(count("settlement_audit")).isEqualTo(1);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES(?,'EXTERNAL_CLEARING','ACTIVE')",
        uuid(80));
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available)"
            + " VALUES(?,'CUSTOMER','TQUOTE',1000)",
        company.accountId());
    engine.start();
    var result =
        engine
            .submit(
                new SettlementTask.Create(
                    company.actorId(), "ui-request", "TQUOTE", new java.math.BigDecimal("100")))
            .await(java.time.Duration.ofSeconds(10));
    web.perform(get("/admin/settlements/ui").with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(org.hamcrest.Matchers.containsString(result.settlementId().toString())))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("_csrf")));
    web.perform(
            post("/admin/settlements/ui/decision")
                .with(login())
                .with(csrf())
                .param("id", result.settlementId().toString())
                .param("requestId", "approve-ui")
                .param("action", "APPROVE")
                .param("reason", "승인"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("SETTLEMENT_APPROVED")));
    web.perform(get("/admin/settlements/results/approve-ui").with(login()))
        .andExpect(status().isOk());
    assertThat(count("settlement_audit")).isEqualTo(2);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/settlements/ui").with(login())).andExpect(status().isForbidden());
    assertThatThrownBy(
            () ->
                settlements.configure(
                    ADMIN,
                    new SettlementService.Policy(
                        company.partnerId(),
                        "TQUOTE",
                        "sim-ui",
                        "1",
                        "1",
                        "1000",
                        "UTC",
                        "23:00",
                        true,
                        "권한 없음")))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  }
}
