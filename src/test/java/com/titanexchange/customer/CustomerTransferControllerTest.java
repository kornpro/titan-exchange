package com.titanexchange.customer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.api.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class CustomerTransferControllerTest {
  private final CustomerWebIdentity identity = mock(CustomerWebIdentity.class);
  private final DepositController deposits = mock(DepositController.class);
  private final WithdrawalController withdrawals = mock(WithdrawalController.class);
  private final CustomerTransferController controller =
      new CustomerTransferController(identity, deposits, withdrawals);
  private final Authentication user = mock(Authentication.class);

  @Test
  void pageRendersEmptyHistoriesAndWithdrawalForm() throws Exception {
    var jwt = Jwt.withTokenValue("test").header("alg", "RS256").subject("buyer").build();
    when(user.getName()).thenReturn("buyer");
    when(identity.jwt(user, "deposits:read")).thenReturn(jwt);
    when(identity.jwt(user, "withdrawals:read")).thenReturn(jwt);
    when(deposits.list(eq(jwt), any(), any(), isNull(), isNull()))
        .thenReturn(new HistoryPage<>(List.of(), null, false));
    when(withdrawals.list(eq(jwt), any(), any(), isNull(), isNull()))
        .thenReturn(new HistoryPage<>(List.of(), null, false));
    var resolver = new ClassLoaderTemplateResolver();
    resolver.setPrefix("templates/");
    resolver.setSuffix(".html");
    resolver.setCharacterEncoding("UTF-8");
    var engine = new SpringTemplateEngine();
    engine.setTemplateResolver(resolver);
    var views = new ThymeleafViewResolver();
    views.setTemplateEngine(engine);
    views.setCharacterEncoding("UTF-8");
    var mvc = MockMvcBuilders.standaloneSetup(controller).setViewResolvers(views).build();
    mvc.perform(
            get("/trade/transfers")
                .principal(user)
                .requestAttr("_csrf", new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "test-csrf")))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("모의 출금 신청")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("조회 기간의 입금이 없습니다.")));
  }

  @Test
  void missingWithdrawalPermissionNeverCallsBusinessOperation() {
    when(identity.jwt(user, "withdrawals:write"))
        .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
    var body = new WithdrawalController.Body("request", "BTC", "address", "", "1");
    assertThatThrownBy(() -> controller.request(user, body))
        .isInstanceOf(ResponseStatusException.class);
    verifyNoInteractions(withdrawals);
  }
}
