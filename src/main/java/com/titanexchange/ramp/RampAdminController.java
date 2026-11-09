package com.titanexchange.ramp;

import com.titanexchange.admin.AdminAccess;
import com.titanexchange.trading.RampTask;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/ramps")
@ConditionalOnProperty(name = "titan.ramp.enabled", havingValue = "true")
public class RampAdminController {
  public record Decision(String requestId, RampTask.Action action, String reason) {}

  private final RampService service;

  public RampAdminController(RampService service) {
    this.service = service;
  }

  @PostMapping("/policy")
  public void configure(
      @RequestAttribute("adminAccess") AdminAccess access, @RequestBody RampService.Policy p) {
    service.configure(UUID.fromString(access.id()), p);
  }

  @PostMapping("/{id}/decision")
  public ResponseEntity<?> decide(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody Decision body) {
    if (!Set.of(
            RampTask.Action.RESUME,
            RampTask.Action.REFUND,
            RampTask.Action.CHECK,
            RampTask.Action.CANCEL)
        .contains(body.action())) throw new IllegalArgumentException("관리자 조치 오류");
    UUID admin = UUID.fromString(access.id());
    return service.submit(
        new RampTask.Decision(
            service.adminActor(admin), body.requestId(), id, admin, body.action(), body.reason()));
  }

  @GetMapping
  public Object list(
      @RequestParam Instant from,
      @RequestParam Instant to,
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

  @GetMapping("/results/{requestId}")
  public Object result(
      @RequestAttribute("adminAccess") AdminAccess access, @PathVariable String requestId) {
    return service.result(service.adminActor(UUID.fromString(access.id())), requestId);
  }
}
