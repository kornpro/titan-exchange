package com.titanexchange.settlement;

import com.titanexchange.admin.AdminAccess;
import com.titanexchange.trading.SettlementTask;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@Controller
@RequestMapping("/admin/settlements/ui")
@ConditionalOnProperty(name = "titan.settlement.enabled", havingValue = "true")
public class SettlementAdminPage {
  private final SettlementService service;

  public SettlementAdminPage(SettlementService service) {
    this.service = service;
  }

  @ModelAttribute("adminAccess")
  public AdminAccess access(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute("adminAccess");
  }

  @GetMapping
  public String page(
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to,
      @RequestParam(required = false) UUID partner,
      @RequestParam(required = false) UUID after,
      Model model) {
    if (from == null) from = LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1);
    if (to == null) to = from.plusDays(3);
    model.addAttribute(
        "page",
        JsonMapper.builder()
            .build()
            .convertValue(service.list(partner, from, to, after, 50), Map.class));
    model.addAttribute("from", from);
    model.addAttribute("to", to);
    model.addAttribute("partner", partner);
    model.addAttribute("requestId", UUID.randomUUID().toString());
    return "admin/settlements";
  }

  @PostMapping("/policy")
  public String policy(
      @RequestAttribute("adminAccess") AdminAccess access,
      @ModelAttribute SettlementService.Policy policy) {
    service.configure(UUID.fromString(access.id()), policy);
    return "redirect:/admin/settlements/ui";
  }

  @PostMapping("/decision")
  public String decide(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID id,
      @RequestParam String requestId,
      @RequestParam SettlementTask.Action action,
      @RequestParam String reason,
      Model model) {
    UUID admin = UUID.fromString(access.id());
    var response =
        service.submit(
            new SettlementTask.Decision(
                service.adminActor(admin), requestId, id, admin, action, reason));
    model.addAttribute("status", response.getStatusCode().value());
    model.addAttribute("requestId", requestId);
    model.addAttribute("result", response.getBody());
    return "admin/settlement-result";
  }
}
