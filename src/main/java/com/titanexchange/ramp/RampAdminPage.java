package com.titanexchange.ramp;

import com.titanexchange.admin.AdminAccess;
import com.titanexchange.trading.RampTask;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@Controller
@RequestMapping("/admin/ramps/ui")
@ConditionalOnProperty(name = "titan.ramp.enabled", havingValue = "true")
public class RampAdminPage {
  private final RampService service;

  public RampAdminPage(RampService service) {
    this.service = service;
  }

  @ModelAttribute("adminAccess")
  public AdminAccess access(HttpServletRequest r) {
    return (AdminAccess) r.getAttribute("adminAccess");
  }

  @GetMapping
  public String page(
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to,
      @RequestParam(required = false) UUID partner,
      @RequestParam(required = false) UUID after,
      Model m) {
    if (from == null) from = LocalDate.now(ZoneOffset.UTC).minusDays(1);
    if (to == null) to = from.plusDays(3);
    m.addAttribute(
        "page",
        JsonMapper.builder()
            .build()
            .convertValue(
                service.list(
                    partner,
                    from.atStartOfDay(ZoneOffset.UTC).toInstant(),
                    to.atStartOfDay(ZoneOffset.UTC).toInstant(),
                    after,
                    50),
                Map.class));
    m.addAttribute("from", from);
    m.addAttribute("to", to);
    m.addAttribute("partner", partner);
    m.addAttribute("requestId", UUID.randomUUID().toString());
    return "admin/ramps";
  }

  @PostMapping("/policy")
  public String policy(
      @RequestAttribute("adminAccess") AdminAccess access,
      @ModelAttribute RampService.Policy policy) {
    service.configure(UUID.fromString(access.id()), policy);
    return "redirect:/admin/ramps/ui";
  }

  @PostMapping("/decision")
  public String decide(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID id,
      @RequestParam String requestId,
      @RequestParam RampTask.Action action,
      @RequestParam String reason,
      Model m) {
    if (!Set.of(
            RampTask.Action.RESUME,
            RampTask.Action.REFUND,
            RampTask.Action.CHECK,
            RampTask.Action.CANCEL)
        .contains(action)) throw new IllegalArgumentException("관리자 조치 오류");
    UUID admin = UUID.fromString(access.id());
    var result =
        service.submit(
            new RampTask.Decision(service.adminActor(admin), requestId, id, admin, action, reason));
    m.addAttribute("status", result.getStatusCode().value());
    m.addAttribute("requestId", requestId);
    m.addAttribute("result", result.getBody());
    return "admin/ramp-result";
  }
}
