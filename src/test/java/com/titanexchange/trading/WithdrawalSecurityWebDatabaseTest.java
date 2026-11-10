package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.customer.CustomerWebIdentity;
import com.titanexchange.withdrawalsecurity.*;
import java.time.Instant;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(
    properties = {
      "titan.customer-web.enabled=true",
      "titan.security.enabled=true",
      "titan.withdrawal-security.enabled=true",
      "titan.withdrawal-security.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    })
class WithdrawalSecurityWebDatabaseTest extends TradingDatabaseSupport {
  @Autowired WebApplicationContext context;
  @Autowired TradingEngine engine;

  @TestBean(name = "customerWebIdentity", methodName = "testIdentity")
  CustomerWebIdentity identity;

  @MockitoBean JwtDecoder decoder;
  MockMvc web;
  Jwt token;

  static CustomerWebIdentity testIdentity() {
    var registration =
        ClientRegistration.withRegistrationId("customer")
            .clientId("customer")
            .clientSecret("test-only")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/customer")
            .scope("openid")
            .authorizationUri("https://login.test/authorize")
            .tokenUri("https://login.test/token")
            .jwkSetUri("https://login.test/jwks")
            .userInfoUri("https://login.test/user")
            .userNameAttributeName("sub")
            .clientName("customer")
            .build();
    var repo = new InMemoryClientRegistrationRepository(registration);
    var mock = mock(CustomerWebIdentity.class);
    when(mock.clients()).thenReturn(repo);
    when(mock.authorizations()).thenReturn(new InMemoryOAuth2AuthorizedClientService(repo));
    return mock;
  }

  OidcLoginRequestPostProcessor login(long secondsAgo) {
    return oidcLogin()
        .clientRegistration(identity.clients().findByRegistrationId("customer"))
        .idToken(
            t ->
                t.issuer("https://login.test")
                    .subject("buyer")
                    .claim("auth_time", Instant.now().minusSeconds(secondsAgo)));
  }

  @BeforeEach
  void setup() {
    sql.update(
        "UPDATE exchange.principals SET issuer='https://login.test' WHERE id=?", BUYER_ACTOR);
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules"
            + " VALUES('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    token =
        Jwt.withTokenValue("test")
            .header("alg", "RS256")
            .issuer("https://login.test")
            .subject("buyer")
            .claim("scope", "withdrawals:write withdrawals:read")
            .build();
    when(identity.jwt(any(), eq("withdrawals:write"))).thenReturn(token);
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  @Test
  void freshLoginCsrfSecretDisplayAndPublicWithdrawalGate() throws Exception {
    web.perform(get("/trade/security")).andExpect(status().isUnauthorized());
    web.perform(post("/trade/security/otp/setup").with(login(0))).andExpect(status().isForbidden());
    web.perform(post("/trade/security/otp/setup").with(login(600)).with(csrf()))
        .andExpect(status().isUnauthorized());
    var result =
        web.perform(post("/trade/security/otp/setup").with(login(0)).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn();
    var enrollment =
        (CustomerOtpService.Enrollment) result.getModelAndView().getModel().get("enrollment");
    web.perform(get("/trade/security").with(login(0)))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(enrollment.secret()))));
    web.perform(
            post("/trade/security/otp/confirm")
                .with(login(0))
                .with(csrf())
                .param("code", Totp.code(enrollment.secret(), Instant.now().getEpochSecond() / 30)))
        .andExpect(status().is3xxRedirection());
    sql.update("UPDATE exchange.customer_otp SET last_step=-1 WHERE actor_id=?", BUYER_ACTOR);
    web.perform(
            post("/trade/security/addresses")
                .with(login(0))
                .with(csrf())
                .param("asset", "TQUOTE")
                .param("network", "SIM")
                .param("address", "sim-wallet")
                .param("memo", "")
                .param("label", "내 안전 주소")
                .param("code", Totp.code(enrollment.secret(), Instant.now().getEpochSecond() / 30)))
        .andExpect(status().is3xxRedirection());
    web.perform(get("/trade/security").with(login(0)))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("내 안전 주소")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("대기 중")));
    String body =
        "{\"requestId\":\"web-test\",\"asset\":\"TQUOTE\",\"address\":\"sim-wallet\",\"memo\":\"\",\"amount\":\"10\"}";
    web.perform(
            post("/v1/withdrawals")
                .with(
                    jwt()
                        .jwt(token)
                        .authorities(new SimpleGrantedAuthority("SCOPE_withdrawals:write")))
                .contentType("application/json")
                .content(body))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("WITHDRAWAL_ADDRESS_WAITING"));
    balance(BUYER, "TQUOTE", "1000", "0");
    sql.update(
        "UPDATE exchange.withdrawal_addresses SET available_at=clock_timestamp()-interval '1"
            + " second' WHERE actor_id=?",
        BUYER_ACTOR);
    web.perform(
            post("/v1/withdrawals")
                .with(
                    jwt()
                        .jwt(token)
                        .authorities(new SimpleGrantedAuthority("SCOPE_withdrawals:write")))
                .contentType("application/json")
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("WITHDRAWAL_REQUESTED"));
    balance(BUYER, "TQUOTE", "989", "11");
  }

  @Test
  void reauthenticationRequestsPasswordAndNoStaleSessionEnrollment() throws Exception {
    String location =
        web.perform(get("/oauth2/authorization/customer"))
            .andExpect(status().is3xxRedirection())
            .andReturn()
            .getResponse()
            .getHeader("Location");
    assertThat(location).contains("prompt=login", "max_age=0");
    web.perform(
            post("/trade/security/otp/setup")
                .with(
                    oidcLogin()
                        .clientRegistration(identity.clients().findByRegistrationId("customer")))
                .with(csrf()))
        .andExpect(status().isUnauthorized());
    assertThat(sql.queryForObject("SELECT count(*) FROM exchange.customer_otp", Long.class))
        .isZero();
  }
}
