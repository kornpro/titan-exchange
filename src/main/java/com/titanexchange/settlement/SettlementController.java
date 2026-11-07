package com.titanexchange.settlement;

import com.titanexchange.partner.PartnerIdentity;
import com.titanexchange.trading.*;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/partner/v1/settlements")
@ConditionalOnProperty(name = "titan.settlement.enabled", havingValue = "true")
public class SettlementController {
  public record Create(String requestId, String asset, String amount) {}

  public record Cancel(String requestId, String reason) {}

  private final SettlementService service;

  public SettlementController(SettlementService service) {
    this.service = service;
  }

  @PostMapping
  public ResponseEntity<?> create(
      @AuthenticationPrincipal PartnerIdentity who, @RequestBody Create body) {
    return service.submit(
        new SettlementTask.Create(
            who.actorId(),
            body.requestId(),
            body.asset(),
            SettlementProcessor.decimal(body.amount())));
  }

  @PostMapping("/{id}/cancel")
  public ResponseEntity<?> cancel(
      @AuthenticationPrincipal PartnerIdentity who,
      @PathVariable UUID id,
      @RequestBody Cancel body) {
    return service.submit(
        new SettlementTask.Decision(
            who.actorId(),
            body.requestId(),
            id,
            null,
            SettlementTask.Action.CANCEL,
            body.reason()));
  }

  @GetMapping
  public Object list(
      @AuthenticationPrincipal PartnerIdentity who,
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam(required = false) UUID after,
      @RequestParam(defaultValue = "50") int size) {
    return service.list(who.partnerId(), from, to, after, size);
  }

  @GetMapping("/{id}")
  public Object detail(@AuthenticationPrincipal PartnerIdentity who, @PathVariable UUID id) {
    return service.detail(id, who.partnerId());
  }

  @GetMapping("/{id}/checks")
  public Object checks(
      @AuthenticationPrincipal PartnerIdentity who,
      @PathVariable UUID id,
      @RequestParam(defaultValue = "0") long after) {
    return service.checks(id, who.partnerId(), after);
  }
}
