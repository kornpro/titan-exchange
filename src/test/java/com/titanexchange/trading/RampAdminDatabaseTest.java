package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.partner.PartnerManagementService;
import com.titanexchange.ramp.*;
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
      "titan.ramp.enabled=true",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"local\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}",
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050"
    })
class RampAdminDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71), ACTOR = uuid(72);
  @Autowired WebApplicationContext context;
  @Autowired PartnerManagementService partners;
  @Autowired RampService ramps;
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
        .idToken(t -> t.issuer("https://login.test").subject("ramp-admin"));
  }

  @BeforeEach
  void setup() {
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://login.test','ramp-admin')",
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
    web.perform(get("/admin/ramps/ui").with(login())).andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='SUPERADMIN'",
        ADMIN);
    var company = partners.create(ADMIN, "ui-company", 60, "https://localhost/hook", "local", "시험");
    web.perform(post("/admin/ramps/ui/policy").with(login())).andExpect(status().isForbidden());
    web.perform(
            post("/admin/ramps/ui/policy")
                .with(login())
                .with(csrf())
                .param("partner", company.partnerId().toString())
                .param("market", MARKET.toString())
                .param("liquidity", SELLER.toString())
                .param("price", "100")
                .param("source", "sim-source")
                .param("beneficiary", "sim-ui")
                .param("fee", "1")
                .param("minimum", "2")
                .param("maximum", "1000")
                .param("quoteSeconds", "60")
                .param("fundingSeconds", "120")
                .param("approved", "true")
                .param("enabled", "true")
                .param("reason", "화면 계약"))
        .andExpect(status().is3xxRedirection());
    assertThat(count("ramp_audit")).isEqualTo(1);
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
                new RampTask.Quote(
                    company.actorId(), "ui-request", MARKET, "ON", new java.math.BigDecimal("101")))
            .await(java.time.Duration.ofSeconds(10));
    web.perform(get("/admin/ramps/ui").with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString(result.rampId().toString())))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("_csrf")));
    web.perform(
            post("/admin/ramps/ui/decision")
                .with(login())
                .with(csrf())
                .param("id", result.rampId().toString())
                .param("requestId", "cancel-ui")
                .param("action", "CANCEL")
                .param("reason", "승인"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("RAMP_CANCELED")));
    web.perform(get("/admin/ramps/results/cancel-ui").with(login())).andExpect(status().isOk());
    assertThat(count("ramp_audit")).isEqualTo(2);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/ramps/ui").with(login())).andExpect(status().isForbidden());
    assertThatThrownBy(
            () ->
                ramps.configure(
                    ADMIN,
                    new RampService.Policy(
                        company.partnerId(),
                        MARKET,
                        SELLER,
                        "100",
                        "1",
                        "2",
                        "1000",
                        60,
                        120,
                        "sim-source",
                        "sim-ui",
                        true,
                        true,
                        "권한 없음")))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  }
}
