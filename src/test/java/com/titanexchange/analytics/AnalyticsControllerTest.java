package com.titanexchange.analytics;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titan.analytics.core.AnalyticsEvent;
import com.titan.analytics.ingestion.EventIngestion;
import com.titan.analytics.titan.TitanEvents;
import com.titanexchange.api.CustomerOrderMapper;
import com.titanexchange.customer.CustomerWebIdentity;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

class AnalyticsControllerTest {
  @Test
  void administratorPageRendersMetricsAndShowsStorageFailure() throws Exception {
    var store = mock(com.titan.analytics.clickhouse.ClickHouseAnalytics.class);
    when(store.report("test", 24))
        .thenReturn(
            "{\"category\":\"FEE\",\"dimension\":\"BTC/KRW\",\"unit\":\"KRW\",\"event_count\":2,\"amount\":\"0.2\",\"average_amount\":\"0.1\"}");
    var outbox = mock(AnalyticsOutboxMapper.class);
    var controller = new AnalyticsController(null, null, null, null, store, outbox, "test");
    var resolver = new org.thymeleaf.templateresolver.ClassLoaderTemplateResolver();
    resolver.setPrefix("templates/");
    resolver.setSuffix(".html");
    resolver.setCharacterEncoding("UTF-8");
    var engine = new org.thymeleaf.spring6.SpringTemplateEngine();
    engine.setTemplateResolver(resolver);
    var views = new org.thymeleaf.spring6.view.ThymeleafViewResolver();
    views.setTemplateEngine(engine);
    views.setCharacterEncoding("UTF-8");
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
            .setViewResolvers(views)
            .build();
    var admin = new com.titanexchange.admin.AdminAccess("test", "관리자", Set.of("ORDER_READ"));
    mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                    "/admin/analytics")
                .requestAttr(com.titanexchange.admin.AdminAuthorization.REQUEST_ATTRIBUTE, admin))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string(org.hamcrest.Matchers.containsString("0.2")));
    when(store.report("test", 24)).thenThrow(new IllegalStateException());
    mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                    "/admin/analytics")
                .requestAttr(com.titanexchange.admin.AdminAuthorization.REQUEST_ATTRIBUTE, admin))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                .isServiceUnavailable())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string(org.hamcrest.Matchers.containsString("조회하지 못했습니다")));
  }

  @Test
  void usesServerIdentityAndRejectsOversizedOrFinancialBehavior() throws Exception {
    var identity = mock(CustomerWebIdentity.class);
    var provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(identity);
    var user = mock(Authentication.class);
    var jwt =
        Jwt.withTokenValue("test")
            .header("alg", "RS256")
            .issuer("https://test.invalid")
            .subject("buyer")
            .build();
    when(identity.jwt(user, "orders:read")).thenReturn(jwt);
    var customers = mock(CustomerOrderMapper.class);
    when(customers.findActor("https://test.invalid", "buyer")).thenReturn("internal-customer");
    var sent = new ArrayList<AnalyticsEvent>();
    var events = new TitanEvents("isolated-test-key-with-at-least-32-characters");
    var controller =
        new AnalyticsController(
            provider,
            customers,
            events,
            new EventIngestion(sent::add, Set.of("PAGE_VIEW"), Clock.systemUTC(), 1000),
            null,
            null,
            "test");
    var request = new MockHttpServletRequest();
    request.setContent(new byte[4097]);
    var size = assertThrows(ResponseStatusException.class, () -> controller.collect(user, request));
    assertEquals(413, size.getStatusCode().value());
    request.setContent(
        ("{\"eventId\":\""
                + UUID.randomUUID()
                + "\",\"occurredAt\":\""
                + Instant.now()
                + "\",\"page\":\"TRADE\"}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    controller.collect(user, request);
    assertEquals(1, sent.size());
    assertEquals(events.subject("internal-customer"), sent.getFirst().subject());
    assertEquals("PAGE_VIEW", sent.getFirst().category());
    var bad = new MockHttpServletRequest();
    bad.setContent(
        ("{\"eventId\":\""
                + UUID.randomUUID()
                + "\",\"occurredAt\":\""
                + Instant.now()
                + "\",\"page\":\"TRADE_SETTLED\"}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertEquals(
        400,
        assertThrows(ResponseStatusException.class, () -> controller.collect(user, bad))
            .getStatusCode()
            .value());
    assertEquals(1, sent.size());
  }
}
