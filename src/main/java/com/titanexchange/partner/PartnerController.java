package com.titanexchange.partner;

import com.titanexchange.api.*;
import com.titanexchange.common.JsonSupport;
import com.titanexchange.matching.*;
import com.titanexchange.trading.OrderOutcome;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/partner/v1")
@ConditionalOnProperty(name = "titan.partner.enabled", havingValue = "true")
public class PartnerController {
  private final OrderGateway gateway;
  private final CustomerOrderMapper orders;
  private final CustomerHistoryService history;
  private final BalanceQueryService balances;
  private final PartnerMapper partners;
  private final JsonMapper json = JsonSupport.mapper();

  public PartnerController(
      OrderGateway gateway,
      CustomerOrderMapper orders,
      CustomerHistoryService history,
      BalanceQueryService balances,
      PartnerMapper partners) {
    this.gateway = gateway;
    this.orders = orders;
    this.history = history;
    this.balances = balances;
    this.partners = partners;
  }

  @PostMapping("/orders")
  public ResponseEntity<?> place(
      @AuthenticationPrincipal PartnerIdentity partner,
      @RequestBody OrderController.PlaceBody body) {
    return gateway.place(partner.actorId(), body);
  }

  @PostMapping("/orders/{orderId}/cancel")
  public ResponseEntity<?> cancel(
      @AuthenticationPrincipal PartnerIdentity partner,
      @PathVariable UUID orderId,
      @RequestBody OrderController.CancelBody body) {
    return gateway.cancel(partner.actorId(), orderId, body.requestId());
  }

  @GetMapping("/results/{requestId}")
  public OrderOutcome result(
      @AuthenticationPrincipal PartnerIdentity partner, @PathVariable String requestId) {
    if (requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("주문 번호는 1~128자입니다.");
    String body = orders.findResult(partner.actorId(), requestId);
    if (body == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "RESULT_NOT_FOUND");
    return json.readValue(body, OrderOutcome.class);
  }

  @GetMapping("/orders/{orderId}")
  public OrderDetail order(
      @AuthenticationPrincipal PartnerIdentity partner, @PathVariable UUID orderId) {
    var result = orders.findOrder(partner.actorId(), orderId);
    if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND");
    return result;
  }

  @GetMapping("/orders")
  public HistoryPage<OrderDetail> orders(
      @AuthenticationPrincipal PartnerIdentity partner,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) String market,
      @RequestParam(required = false) Side side,
      @RequestParam(required = false) OrderStatus status,
      @RequestParam(defaultValue = "50") int size,
      @RequestParam(required = false) String cursor) {
    return history.orders(partner.actorId(), from, to, market, side, status, size, cursor);
  }

  @GetMapping("/trades")
  public HistoryPage<TradeDetail> trades(
      @AuthenticationPrincipal PartnerIdentity partner,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) String market,
      @RequestParam(required = false) Side side,
      @RequestParam(defaultValue = "50") int size,
      @RequestParam(required = false) String cursor) {
    return history.trades(partner.actorId(), from, to, market, side, size, cursor);
  }

  @GetMapping("/balances")
  public BalancePage balances(
      @AuthenticationPrincipal PartnerIdentity partner,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int size) {
    return balances.findPage(partner.actorId(), cursor, size);
  }

  @GetMapping("/deliveries/{commandId}")
  public Object delivery(
      @AuthenticationPrincipal PartnerIdentity partner, @PathVariable UUID commandId) {
    String body = partners.delivery(partner.partnerId(), commandId);
    if (body == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "DELIVERY_NOT_FOUND");
    return json.readTree(body);
  }
}
