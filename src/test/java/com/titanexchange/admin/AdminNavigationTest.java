package com.titanexchange.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class AdminNavigationTest {
  @Test
  void enabledFeaturesStillRequireTheirOwnPermission() throws Exception {
    String html = render(true, Set.of("ORDER_READ"));
    assertThat(html).contains("href=\"/admin/analytics\"");
    assertThat(html).doesNotContain("href=\"/admin/ramps/ui\"",
        "href=\"/admin/partners/ui\"",
        "href=\"/admin/settlements/ui\"");
  }

  @Test
  void disabledFeaturesAreHiddenEvenForPrivilegedAdministrators() throws Exception {
    String html = render(false, Set.of("RAMP_MANAGE", "PARTNER_MANAGE", "SETTLEMENT_MANAGE", "ORDER_READ"));
    assertThat(html).doesNotContain("href=\"/admin/ramps/ui\"",
        "href=\"/admin/partners/ui\"",
        "href=\"/admin/settlements/ui\"",
        "href=\"/admin/analytics\"");
  }

  @Test
  void enabledAndAuthorizedFeaturesAreVisible() throws Exception {
    String html = render(true, Set.of("RAMP_MANAGE", "PARTNER_MANAGE", "SETTLEMENT_MANAGE", "ORDER_READ"));
    assertThat(html).contains("href=\"/admin/ramps/ui\"",
        "href=\"/admin/partners/ui\"",
        "href=\"/admin/settlements/ui\"",
        "href=\"/admin/analytics\"");
  }

  private String render(boolean enabled, Set<String> permissions) throws Exception {
    var resolver = new ClassLoaderTemplateResolver();
    resolver.setPrefix("templates/");
    resolver.setSuffix(".html");
    resolver.setCharacterEncoding("UTF-8");
    var engine = new SpringTemplateEngine();
    engine.setTemplateResolver(resolver);
    var views = new ThymeleafViewResolver();
    views.setTemplateEngine(engine);
    var mvc = MockMvcBuilders
        .standaloneSetup(new MenuController(new AdminAccess("test", "관리자", permissions)))
        .setControllerAdvice(new AdminNavigationAdvice(enabled, enabled, enabled, enabled))
        .setViewResolvers(views)
        .build();
    return mvc.perform(get("/navigation-test")).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
  }

  @Controller
  static class MenuController {
    private final AdminAccess access;

    MenuController(AdminAccess access) {
      this.access = access;
    }

    @GetMapping("/navigation-test")
    String page(Model model) {
      model.addAttribute("adminAccess", access);
      model.addAttribute("title", "메뉴 확인");
      return "admin/layout";
    }
  }
}
