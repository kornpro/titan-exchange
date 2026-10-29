package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.bitcoin.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = "titan.admin.enabled=true")
@Import(BitcoinOpeningDatabaseTest.Config.class)
class BitcoinOpeningDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71), PRINCIPAL = uuid(72), CLEARING = uuid(80);
  static final String WALLET = "http://127.0.0.1:18453/wallet/test-opening";
  @Autowired BitcoinWalletOpeningService openings;
  @Autowired BitcoinWalletOpeningMapper mapper;
  @Autowired WebApplicationContext context;

  @TestBean(name = "adminClients", methodName = "clients")
  ClientRegistrationRepository clients;

  MockMvc web;

  static ClientRegistrationRepository clients() {
    return AdminDatabaseTest.testAdminClients();
  }

  @TestConfiguration
  static class Config {
    @Bean
    BitcoinWalletOpeningService openingService(
        BitcoinWalletOpeningMapper mapper,
        org.springframework.transaction.PlatformTransactionManager manager) {
      return new BitcoinWalletOpeningService(mapper, manager, WALLET, CLEARING.toString(), "");
    }
  }

  @BeforeEach
  void setup() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','https://login.test','operator')",
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'운영 담당자')",
        ADMIN,
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
          .OidcLoginRequestPostProcessor
      login() {
    return oidcLogin()
        .clientRegistration(clients.findByRegistrationId("admin"))
        .idToken(token -> token.issuer("https://login.test").subject("operator"));
  }

  BitcoinWalletOpening save(UUID request, long previous, String amount) {
    return openings.save(
        ADMIN, request, previous, amount, "준비 송금 기록 1번: " + amount, "최초 등록 또는 정정", true);
  }

  @Test
  void savesHistoryAndTraceWithoutChangingBalancesAndSurvivesNewService() {
    var trace = com.titanexchange.logging.TraceContext.root();
    BitcoinWalletOpening first;
    try (var ignored = com.titanexchange.logging.MdcScope.open(trace)) {
      first = save(UUID.randomUUID(), 0, "100");
    }
    assertThat(first.adminId()).isEqualTo(ADMIN.toString());
    assertThat(first.rootUuid()).isEqualTo(trace.rootUuid());
    assertThat(first.uuid()).isNotEqualTo(trace.uuid());
    var second = save(UUID.randomUUID(), first.id(), "101");
    assertThat(second.previousId()).isEqualTo(first.id());
    assertThat(openings.history(null))
        .extracting(BitcoinWalletOpening::id)
        .containsExactly(second.id(), first.id());
    assertThat(openings.history(second.id()))
        .extracting(BitcoinWalletOpening::id)
        .containsExactly(first.id());
    var restarted =
        new BitcoinWalletOpeningService(
            mapper, transactionManager, WALLET, CLEARING.toString(), "99");
    assertThat(restarted.effectiveAmount()).isEqualByComparingTo("101");
    var otherWallet =
        new BitcoinWalletOpeningService(
            mapper, transactionManager, WALLET + "-other", CLEARING.toString(), "99");
    assertThat(otherWallet.effectiveAmount()).isEqualByComparingTo("99");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(sql.queryForObject("SELECT count(*) FROM exchange.ledger_entries", Integer.class))
        .isZero();
  }

  @Test
  void sameRequestIsIdempotentButChangedPayloadAndStaleFormAreRejected() {
    UUID key = UUID.randomUUID();
    var first = save(key, 0, "10");
    assertThat(save(key, 0, "10").id()).isEqualTo(first.id());
    assertThatThrownBy(() -> save(key, 0, "11"))
        .isInstanceOf(BitcoinWalletOpeningService.Conflict.class);
    assertThatThrownBy(() -> save(UUID.randomUUID(), 0, "12"))
        .isInstanceOf(BitcoinWalletOpeningService.Conflict.class);
    assertThat(openings.history(null)).hasSize(1);
  }

  @Test
  void twoFirstWritersCannotOverwriteEachOther() throws Exception {
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      Callable<Boolean> write =
          () -> {
            start.await();
            try {
              save(UUID.randomUUID(), 0, "10");
              return true;
            } catch (BitcoinWalletOpeningService.Conflict expected) {
              return false;
            }
          };
      var first = executor.submit(write);
      var second = executor.submit(write);
      start.countDown();
      assertThat(
              java.util.List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
    }
    assertThat(openings.history(null)).hasSize(1);
  }

  @Test
  void invalidValuesAndRevokedPermissionLeaveNoRecord() {
    for (String amount :
        new String[] {"-1", "1.000000001", "NaN", "1e2", "100000000000000000000", ""})
      assertThatThrownBy(() -> save(UUID.randomUUID(), 0, amount))
          .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> openings.save(ADMIN, UUID.randomUUID(), 0, "0", " ", "등록", true))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> openings.save(ADMIN, UUID.randomUUID(), 0, "0", "근거", "등록", false))
        .isInstanceOf(IllegalArgumentException.class);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    assertThatThrownBy(() -> save(UUID.randomUUID(), 0, "0"))
        .isInstanceOf(AccessDeniedException.class);
    assertThat(openings.current()).isNull();
  }

  @Test
  void webRequiresWritePermissionCsrfAndEscapesEvidence() throws Exception {
    String path = "/admin/reconciliation/bitcoin-wallet/opening";
    web.perform(get(path).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("처음 넣어 둔 실습용 코인")));
    web.perform(post(path).with(login())).andExpect(status().isForbidden());
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("requestId", UUID.randomUUID().toString())
                .param("previousId", "0")
                .param("amount", "0")
                .param("evidence", "<script>alert(1)</script>")
                .param("reason", "처음에는 없음")
                .param("confirmed", "true"))
        .andExpect(status().is3xxRedirection());
    web.perform(get(path).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<script>alert(1)</script>"))));
    web.perform(get(path + "?before=0").with(login())).andExpect(status().isBadRequest());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='VIEWER'",
        ADMIN);
    web.perform(get(path).with(login())).andExpect(status().isOk());
    web.perform(post(path).with(login()).with(csrf())).andExpect(status().isForbidden());
    web.perform(get(path).with(jwt())).andExpect(status().isForbidden());
  }
}
