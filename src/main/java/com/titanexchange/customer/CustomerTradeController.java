package com.titanexchange.customer;

import com.titanexchange.api.*;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.customer-web.enabled", havingValue = "true")
public class CustomerTradeController {
  private final CustomerWebIdentity identity;
  private final OrderController orders;
  private final BalanceController balances;

  public CustomerTradeController(
      CustomerWebIdentity identity, OrderController orders, BalanceController balances) {
    this.identity = identity;
    this.orders = orders;
    this.balances = balances;
  }

  @GetMapping("/trade/login")
  String login() {
    return "customer/login";
  }

  @GetMapping("/trade")
  String page(Authentication user, org.springframework.ui.Model model) {
    boolean loggedIn =
        user
                instanceof
                org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
                    token
            && "customer".equals(token.getAuthorizedClientRegistrationId());
    model.addAttribute("customerLoggedIn", loggedIn);
    model.addAttribute("customerName", loggedIn ? user.getName() : "anonymous");
    return "customer/trade";
  }

  @GetMapping("/trade/api/balances")
  @ResponseBody
  BalancePage balances(Authentication user, @RequestParam(required = false) String cursor) {
    return balances.balances(identity.jwt(user, "balances:read"), cursor, 50);
  }

  @GetMapping("/trade/api/orders")
  @ResponseBody
  HistoryPage<OrderDetail> orders(
      Authentication user,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam String market,
      @RequestParam(required = false) String cursor) {
    return orders.orders(
        identity.jwt(user, "orders:read"), from, to, market, null, null, 30, cursor);
  }

  @GetMapping("/trade/api/trades")
  @ResponseBody
  HistoryPage<TradeDetail> trades(
      Authentication user,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam String market,
      @RequestParam(required = false) String cursor) {
    return orders.trades(identity.jwt(user, "orders:read"), from, to, market, null, 30, cursor);
  }

  @PostMapping("/trade/api/orders")
  @ResponseBody
  ResponseEntity<?> place(Authentication user, @RequestBody OrderController.PlaceBody body) {
    return orders.place(identity.jwt(user, "orders:write"), body);
  }

  @PostMapping("/trade/api/orders/{id}/cancel")
  @ResponseBody
  ResponseEntity<?> cancel(
      Authentication user, @PathVariable UUID id, @RequestBody OrderController.CancelBody body) {
    return orders.cancel(identity.jwt(user, "orders:write"), id, body);
  }

  @GetMapping("/trade/api/results/{id}")
  @ResponseBody
  ResponseEntity<?> result(Authentication user, @PathVariable String id) {
    return orders.result(identity.jwt(user, "orders:read"), id);
  }
}
