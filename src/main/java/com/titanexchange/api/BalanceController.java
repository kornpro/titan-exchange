package com.titanexchange.api;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/balances")
public class BalanceController {
  private final CustomerOrderMapper customers;
  private final BalanceQueryService service;

  public BalanceController(CustomerOrderMapper customers, BalanceQueryService service) {
    this.customers = customers;
    this.service = service;
  }

  @GetMapping
  public BalancePage balances(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int size) {
    String actor = customers.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (actor == null)
      throw new OrderApiException(HttpStatus.FORBIDDEN, "CUSTOMER_NOT_REGISTERED", null);
    return service.findPage(UUID.fromString(actor), cursor, size);
  }
}
