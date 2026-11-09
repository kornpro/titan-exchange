package com.titanexchange.ramp;

import com.titanexchange.partner.PartnerIdentity;
import com.titanexchange.trading.*;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/partner/v1/ramps")
@ConditionalOnProperty(name = "titan.ramp.enabled", havingValue = "true")
public class RampController {
  public record Quote(String requestId, UUID marketId, String direction, String amount) {}

  public record Action(String requestId, String reason) {}

  private final RampService service;

  public RampController(RampService service) {
    this.service = service;
  }

  @PostMapping("/quotes")
  public ResponseEntity<?> quote(
      @AuthenticationPrincipal PartnerIdentity who, @RequestBody Quote body) {
    return service.submit(
        new RampTask.Quote(
            who.actorId(),
            body.requestId(),
            body.marketId(),
            body.direction(),
            SettlementProcessor.decimal(body.amount())));
  }

  @PostMapping("/{id}/accept")
  public ResponseEntity<?> accept(
      @AuthenticationPrincipal PartnerIdentity who,
      @PathVariable UUID id,
      @RequestBody Action body) {
    return decision(who, id, body, RampTask.Action.ACCEPT);
  }

  @PostMapping("/{id}/cancel")
  public ResponseEntity<?> cancel(
      @AuthenticationPrincipal PartnerIdentity who,
      @PathVariable UUID id,
      @RequestBody Action body) {
    return decision(who, id, body, RampTask.Action.CANCEL);
  }

  private ResponseEntity<?> decision(
      PartnerIdentity who, UUID id, Action body, RampTask.Action action) {
    return service.submit(
        new RampTask.Decision(who.actorId(), body.requestId(), id, null, action, body.reason()));
  }

  @GetMapping
  public Object list(
      @AuthenticationPrincipal PartnerIdentity who,
      @RequestParam Instant from,
      @RequestParam Instant to,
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
