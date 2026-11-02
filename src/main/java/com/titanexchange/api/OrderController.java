package com.titanexchange.api;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.matching.OrderStatus;
import com.titanexchange.matching.Side;
import com.titanexchange.trading.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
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
  private final TradingEngine engine;
  private final CustomerOrderMapper mapper;
  private final Duration wait;
  private final JsonMapper json = JsonMapper.builder().build();

  public OrderController(
      CustomerHistoryService history,
      TradingEngine engine,
      CustomerOrderMapper mapper,
      @Value("${titan.trading.response-wait-millis:2000}") long waitMillis) {
    if (waitMillis < 1 || waitMillis > 10000)
      throw new IllegalArgumentException("응답 대기는 1~10000ms입니다.");
    this.history = history;
    this.engine = engine;
    this.mapper = mapper;
    this.wait = Duration.ofMillis(waitMillis);
  }

  @PostMapping("/orders")
  public ResponseEntity<?> place(@AuthenticationPrincipal Jwt jwt, @RequestBody PlaceBody body) {
    UUID actor = actor(jwt);
    if (!"LIMIT".equals(body.type()) || !"GTC".equals(body.timeInForce()))
      throw new OrderApiException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_TYPE", body.requestId());
    if (body.market() == null || !body.market().matches("[A-Z0-9]{2,20}-[A-Z0-9]{2,20}"))
      throw new OrderApiException(HttpStatus.BAD_REQUEST, "INVALID_MARKET", body.requestId());
    String market = mapper.findMarketId(body.market());
    if (market == null)
      throw new OrderApiException(HttpStatus.NOT_FOUND, "MARKET_NOT_FOUND", body.requestId());
    Side side;
    try {
      side = Side.valueOf(body.side() == null ? "" : body.side());
    } catch (IllegalArgumentException error) {
      throw new OrderApiException(HttpStatus.BAD_REQUEST, "INVALID_SIDE", body.requestId());
    }
    PlaceOrder request =
        new PlaceOrder(
            actor,
            body.requestId(),
            UUID.fromString(market),
            side,
            decimal(body.price()),
            decimal(body.quantity()));
    return await(engine.submit(request), body.requestId());
  }

  @PostMapping("/orders/{orderId}/cancel")
  public ResponseEntity<?> cancel(
      @AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId, @RequestBody CancelBody body) {
    return await(
        engine.submit(new CancelOrder(actor(jwt), body.requestId(), orderId)), body.requestId());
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

  private BigDecimal decimal(String value) {
    if (value == null || value.length() > 80 || !value.matches("[0-9]+(\\.[0-9]+)?"))
      throw new IllegalArgumentException("가격·수량은 지수 표기 없는 양수 문자열이어야 합니다.");
    return new BigDecimal(value);
  }

  private ResponseEntity<?> await(OrderTicket ticket, String requestId) {
    try {
      OrderOutcome result = ticket.await(wait);
      if (result.code().equals("ORDER_NOT_FOUND")) return ResponseEntity.status(404).body(result);
      if (result.orderId() == null) return ResponseEntity.unprocessableContent().body(result);
      return ResponseEntity.ok(result);
    } catch (TimeoutException error) {
      // 작업은 큐 또는 거래 스레드에서 계속됩니다. 새 요청 키로 바꾸지 않습니다.
      var trace = MdcScope.current();
      return ResponseEntity.accepted()
          .body(
              new PendingResult(
                  "RESULT_PENDING",
                  requestId,
                  trace == null ? ticket.uuid() : trace.rootUuid(),
                  ticket.uuid()));
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new OrderApiException(
          HttpStatus.SERVICE_UNAVAILABLE, "COMMIT_RESULT_UNKNOWN", requestId);
    } catch (ExecutionException error) {
      Throwable cause = error.getCause();
      if (cause instanceof OrderRequestException) {
        if ("KAFKA_BACKLOG_FULL".equals(cause.getMessage()))
          throw new OrderApiException(
              HttpStatus.SERVICE_UNAVAILABLE, "KAFKA_BACKLOG_FULL", requestId);
        boolean conflict = "IDEMPOTENCY_KEY_CONFLICT".equals(cause.getMessage());
        throw new OrderApiException(
            conflict ? HttpStatus.CONFLICT : HttpStatus.FORBIDDEN,
            conflict ? "IDEMPOTENCY_KEY_CONFLICT" : "CUSTOMER_NOT_ACTIVE",
            requestId);
      }
      if (cause instanceof TradingUnavailableException)
        throw new OrderApiException(HttpStatus.SERVICE_UNAVAILABLE, cause.getMessage(), requestId);
      throw new OrderApiException(
          HttpStatus.SERVICE_UNAVAILABLE, "COMMIT_RESULT_UNKNOWN", requestId);
    }
  }
}
