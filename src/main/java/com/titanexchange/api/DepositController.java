package com.titanexchange.api;

import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/deposits")
public class DepositController {
  private final CustomerOrderMapper identities;
  private final DepositQueryMapper mapper;
  private final DepositQueryService query;

  public DepositController(
      CustomerOrderMapper identities, DepositQueryMapper mapper, DepositQueryService query) {
    this.identities = identities;
    this.mapper = mapper;
    this.query = query;
  }

  private UUID actor(Jwt jwt) {
    String id = identities.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (id == null)
      throw new OrderApiException(HttpStatus.FORBIDDEN, "CUSTOMER_NOT_REGISTERED", null);
    return UUID.fromString(id);
  }

  @GetMapping
  public HistoryPage<DepositView> list(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String cursor) {
    return query.page(actor(jwt), false, from, to, status, cursor);
  }

  @GetMapping("/{id}")
  public DepositView detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    var row = mapper.detail(id, actor(jwt), false);
    if (row == null) throw new OrderApiException(HttpStatus.NOT_FOUND, "DEPOSIT_NOT_FOUND", null);
    return row;
  }
}
