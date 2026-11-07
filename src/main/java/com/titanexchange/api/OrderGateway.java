package com.titanexchange.api;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.matching.Side;
import com.titanexchange.trading.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;

/** 고객과 파트너가 같은 주문 검사·접수·결과 대기 흐름을 사용합니다. */
@Service
public class OrderGateway {
  private final TradingEngine engine;
  private final CustomerOrderMapper mapper;
  private final Duration wait;

  public OrderGateway(
      TradingEngine engine,
      CustomerOrderMapper mapper,
      @Value("${titan.trading.response-wait-millis:2000}") long waitMillis) {
    if (waitMillis < 1 || waitMillis > 10000)
      throw new IllegalArgumentException("응답 대기는 1~10000ms입니다.");
    this.engine = engine;
    this.mapper = mapper;
    this.wait = Duration.ofMillis(waitMillis);
  }

  public ResponseEntity<?> place(UUID actor, OrderController.PlaceBody body) {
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

  public ResponseEntity<?> cancel(UUID actor, UUID orderId, String requestId) {
    return await(engine.submit(new CancelOrder(actor, requestId, orderId)), requestId);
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
              new OrderController.PendingResult(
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
