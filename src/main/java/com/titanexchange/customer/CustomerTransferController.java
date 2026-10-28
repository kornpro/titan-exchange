package com.titanexchange.customer;

import com.titanexchange.api.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.customer-web.enabled", havingValue = "true")
public class CustomerTransferController {
  private final CustomerWebIdentity identity;
  private final DepositController deposits;
  private final WithdrawalController withdrawals;

  public CustomerTransferController(
      CustomerWebIdentity identity, DepositController deposits, WithdrawalController withdrawals) {
    this.identity = identity;
    this.deposits = deposits;
    this.withdrawals = withdrawals;
  }

  @GetMapping("/trade/transfers")
  String page(
      Authentication user,
      Model model,
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) String depositCursor,
      @RequestParam(required = false) String withdrawalCursor) {
    Instant end = to == null ? Instant.now() : to;
    Instant start = from == null ? end.minus(30, ChronoUnit.DAYS) : from;
    model.addAttribute("from", start);
    model.addAttribute("to", end);
    model.addAttribute("customerName", user.getName());
    model.addAttribute("depositCursor", depositCursor);
    model.addAttribute("withdrawalCursor", withdrawalCursor);
    model.addAttribute(
        "deposits",
        deposits.list(identity.jwt(user, "deposits:read"), start, end, null, depositCursor));
    model.addAttribute(
        "withdrawals",
        withdrawals.list(
            identity.jwt(user, "withdrawals:read"), start, end, null, withdrawalCursor));
    return "customer/transfers";
  }

  @PostMapping("/trade/api/withdrawals")
  @ResponseBody
  ResponseEntity<?> request(Authentication user, @RequestBody WithdrawalController.Body body) {
    return withdrawals.request(identity.jwt(user, "withdrawals:write"), body);
  }

  @PostMapping("/trade/api/withdrawals/{id}/cancel")
  @ResponseBody
  ResponseEntity<?> cancel(
      Authentication user,
      @PathVariable UUID id,
      @RequestBody WithdrawalController.CancelBody body) {
    return withdrawals.cancel(identity.jwt(user, "withdrawals:write"), id, body);
  }

  @GetMapping("/trade/api/withdrawals/results/{requestId}")
  @ResponseBody
  Object result(Authentication user, @PathVariable String requestId) {
    return withdrawals.result(identity.jwt(user, "withdrawals:read"), requestId);
  }
}
