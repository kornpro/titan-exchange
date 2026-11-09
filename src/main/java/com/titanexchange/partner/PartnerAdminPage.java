package com.titanexchange.partner;

import com.titanexchange.admin.AdminAccess;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@RequestMapping("/admin/partners/ui")
@ConditionalOnProperty(name = "titan.partner.enabled", havingValue = "true")
public class PartnerAdminPage {
  private final PartnerMapper mapper;
  private final PartnerManagementService service;

  public PartnerAdminPage(PartnerMapper mapper, PartnerManagementService service) {
    this.mapper = mapper;
    this.service = service;
  }

  private UUID admin(AdminAccess access) {
    return UUID.fromString(access.id());
  }

  @ModelAttribute("adminAccess")
  public AdminAccess access(jakarta.servlet.http.HttpServletRequest request) {
    return (AdminAccess) request.getAttribute("adminAccess");
  }

  @GetMapping
  public String page(@RequestParam(required = false) UUID after, Model model) {
    var rows = mapper.list(after, 51);
    boolean next = rows.size() > 50;
    model.addAttribute("partners", rows.subList(0, Math.min(50, rows.size())));
    model.addAttribute("nextCursor", next ? rows.get(49).id() : null);
    return "admin/partners";
  }

  @PostMapping("/create")
  public String create(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam String code,
      @RequestParam int limit,
      @RequestParam String url,
      @RequestParam String key,
      @RequestParam String reason) {
    service.create(admin(access), code, limit, url, key, reason);
    return "redirect:/admin/partners/ui";
  }

  @PostMapping("/issue")
  public String issue(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID partner,
      @RequestParam(defaultValue = "false") boolean read,
      @RequestParam(defaultValue = "false") boolean write,
      @RequestParam(defaultValue = "false") boolean settle,
      @RequestParam(defaultValue = "false") boolean ramp,
      @RequestParam int days,
      @RequestParam String reason,
      Model model,
      HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
    model.addAttribute(
        "issued", service.issue(admin(access), partner, read, write, settle, ramp, days, reason));
    return "admin/partner-key";
  }

  @PostMapping("/revoke")
  public String revoke(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID partner,
      @RequestParam UUID key,
      @RequestParam String reason) {
    service.revoke(admin(access), partner, key, reason);
    return "redirect:/admin/partners/ui";
  }

  @PostMapping("/status")
  public String status(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID partner,
      @RequestParam boolean enabled,
      @RequestParam String reason) {
    service.enabled(admin(access), partner, enabled, reason);
    return "redirect:/admin/partners/ui";
  }

  @PostMapping("/callback-key")
  public String rotate(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID partner,
      @RequestParam String key,
      @RequestParam String reason) {
    service.rotateCallback(admin(access), partner, key, reason);
    return "redirect:/admin/partners/ui";
  }

  @PostMapping("/retry")
  public String retry(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestParam UUID partner,
      @RequestParam UUID command,
      @RequestParam String reason) {
    service.retry(admin(access), partner, command, reason);
    return "redirect:/admin/partners/ui";
  }
}
