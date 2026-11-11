package com.titanexchange.api;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.matching.OrderStatus;
import com.titanexchange.matching.Side;
import com.titanexchange.trading.OrderOutcome;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1")
public class OrderController {
  public record PlaceBody(
      String requestId,
      String market,
      String side,
      String type,
      String timeInForce,
      String price,
      String quantity) {}

  public record CancelBody(String requestId) {}

  public record PendingResult(String code, String requestId, String rootUuid, String uuid) {}

  private final CustomerHistoryService history;
  private final CustomerOrderMapper mapper;
  private final OrderGateway gateway;
  private final JsonMapper json = JsonSupport.mapper();

  public OrderController(
      CustomerHistoryService history, CustomerOrderMapper mapper, OrderGateway gateway) {
    this.history = history;
    this.mapper = mapper;
    this.gateway = gateway;
  }

  @PostMapping("/orders")
  public ResponseEntity<?> place(@AuthenticationPrincipal Jwt jwt, @RequestBody PlaceBody body) {
    return gateway.place(actor(jwt), body);
  }

  @PostMapping("/orders/{orderId}/cancel")
  public ResponseEntity<?> cancel(
      @AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId, @RequestBody CancelBody body) {
    return gateway.cancel(actor(jwt), orderId, body.requestId());
  }

  @GetMapping("/orders")
  public HistoryPage<OrderDetail> orders(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) String market,
      @RequestParam(required = false) Side side,
      @RequestParam(required = false) OrderStatus status,
      @RequestParam(defaultValue = "50") int size,
      @RequestParam(required = false) String cursor) {
    return history.orders(actor(jwt), from, to, market, side, status, size, cursor);
  }

  @GetMapping("/trades")
  public HistoryPage<TradeDetail> trades(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) String market,
      @RequestParam(required = false) Side side,
      @RequestParam(defaultValue = "50") int size,
      @RequestParam(required = false) String cursor) {
    return history.trades(actor(jwt), from, to, market, side, size, cursor);
  }

  @GetMapping("/orders/{orderId}")
  public OrderDetail order(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
    OrderDetail result = mapper.findOrder(actor(jwt), orderId);
    if (result == null) throw new OrderApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", null);
    return result;
  }

  @GetMapping("/commands/by-request-id/{requestId}")
  public ResponseEntity<?> result(
      @AuthenticationPrincipal Jwt jwt, @PathVariable String requestId) {
    if (requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("requestId는 1~128자여야 합니다.");
    String body = mapper.findResult(actor(jwt), requestId);
    if (body == null)
      throw new OrderApiException(HttpStatus.NOT_FOUND, "RESULT_NOT_FOUND", requestId);
    // 조회 성공 여부는 200입니다. 저장된 결과의 code로 원래 업무 성공·거절을 구분합니다.
    return ResponseEntity.ok(json.readValue(body, OrderOutcome.class));
  }

  private UUID actor(Jwt jwt) {
    String id = mapper.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (id == null)
      throw new OrderApiException(HttpStatus.FORBIDDEN, "CUSTOMER_NOT_REGISTERED", null);
    return UUID.fromString(id);
  }
}
