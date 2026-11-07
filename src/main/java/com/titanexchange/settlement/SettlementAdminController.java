package com.titanexchange.settlement;

import com.titanexchange.admin.AdminAccess;
import com.titanexchange.trading.SettlementTask;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/settlements")
@ConditionalOnProperty(name = "titan.settlement.enabled", havingValue = "true")
public class SettlementAdminController {
  public record Decision(String requestId, SettlementTask.Action action, String reason) {}

  private final SettlementService service;

  public SettlementAdminController(SettlementService service) {
    this.service = service;
  }

  @PostMapping("/policy")
  public void policy(
      @RequestAttribute("adminAccess") AdminAccess access,
      @RequestBody SettlementService.Policy body) {
    service.configure(UUID.fromString(access.id()), body);
  }

  @PostMapping("/{id}/decision")
  public ResponseEntity<?> decide(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody Decision body) {
    UUID admin = UUID.fromString(access.id());
    return service.submit(
        new SettlementTask.Decision(
            service.adminActor(admin), body.requestId(), id, admin, body.action(), body.reason()));
  }

  @GetMapping("/results/{requestId}")
  public Object result(
      @RequestAttribute("adminAccess") AdminAccess access, @PathVariable String requestId) {
    return service.result(service.adminActor(UUID.fromString(access.id())), requestId);
  }

  @GetMapping
  public Object list(
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam(required = false) UUID partner,
      @RequestParam(required = false) UUID after,
      @RequestParam(defaultValue = "50") int size) {
    return service.list(partner, from, to, after, size);
  }

  @GetMapping("/{id}")
  public Object detail(@PathVariable UUID id) {
    return service.detail(id, null);
  }

  @GetMapping("/{id}/checks")
  public Object checks(@PathVariable UUID id, @RequestParam(defaultValue = "0") long after) {
    return service.checks(id, null, after);
  }
}
