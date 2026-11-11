package com.titanexchange.api;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.MdcScope;
import com.titanexchange.trading.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1/withdrawals")
public class WithdrawalController {
  public record Body(String requestId, String asset, String address, String memo, String amount) {}

  public record CancelBody(String requestId) {}

  private final TradingEngine engine;
  private final CustomerOrderMapper identities;
  private final WithdrawalQueryMapper mapper;
  private final WithdrawalQueryService query;
  private final Duration wait;
  private final JsonMapper json = JsonSupport.mapper();

  public WithdrawalController(
      TradingEngine engine,
      CustomerOrderMapper identities,
      WithdrawalQueryMapper mapper,
      WithdrawalQueryService query,
      @Value("${titan.trading.response-wait-millis:2000}") long millis) {
    this.engine = engine;
    this.identities = identities;
    this.mapper = mapper;
    this.query = query;
    wait = Duration.ofMillis(millis);
  }

  private UUID actor(Jwt jwt) {
    String id = identities.findActor(jwt.getIssuer().toString(), jwt.getSubject());
    if (id == null)
      throw new OrderApiException(HttpStatus.FORBIDDEN, "CUSTOMER_NOT_REGISTERED", null);
    return UUID.fromString(id);
  }

  @PostMapping
  public ResponseEntity<?> request(@AuthenticationPrincipal Jwt jwt, @RequestBody Body body) {
    if (body.amount() == null
        || body.amount().length() > 80
        || !body.amount().matches("[0-9]+(\\.[0-9]+)?"))
      throw new IllegalArgumentException("금액은 지수 표기 없는 양수 문자열입니다.");
    return await(
        engine.submit(
            new RequestWithdrawal(
                actor(jwt),
                body.requestId(),
                body.asset(),
                body.address(),
                body.memo(),
                new BigDecimal(body.amount()))),
        body.requestId());
  }

  @PostMapping("/{id}/cancel")
  public ResponseEntity<?> cancel(
      @AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody CancelBody body) {
    return await(
        engine.submit(new CancelWithdrawal(actor(jwt), body.requestId(), id)), body.requestId());
  }

  @GetMapping
  public HistoryPage<WithdrawalView> list(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String cursor) {
    return query.page(actor(jwt), false, from, to, status, cursor);
  }

  @GetMapping("/{id}")
  public WithdrawalView detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    var row = mapper.detail(id, actor(jwt), false);
    if (row == null)
      throw new OrderApiException(HttpStatus.NOT_FOUND, "WITHDRAWAL_NOT_FOUND", null);
    return row;
  }

  @GetMapping("/results/{requestId}")
  public OrderOutcome result(@AuthenticationPrincipal Jwt jwt, @PathVariable String requestId) {
    if (requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 키 길이 오류");
    String body = mapper.result(actor(jwt), requestId, false);
    if (body == null)
      throw new OrderApiException(HttpStatus.NOT_FOUND, "RESULT_NOT_FOUND", requestId);
    return json.readValue(body, OrderOutcome.class);
  }

  public static int resultStatus(OrderOutcome result) {
    return switch (result.code()) {
      case "WITHDRAWAL_REQUESTED",
          "WITHDRAWAL_CANCELED",
          "WITHDRAWAL_APPROVED",
          "WITHDRAWAL_REJECTED" ->
          200;
      case "WITHDRAWAL_NOT_FOUND" -> 404;
      case "WITHDRAWAL_STATE_CONFLICT" -> 409;
      default -> 422;
    };
  }

  private static String rejectionCode(String code) {
    // 알려진 업무 거절만 고객에게 전달하며 내부 예외 메시지는 노출하지 않습니다.
    return switch (code) {
      case "WITHDRAWAL_ADDRESS_NOT_ALLOWED",
          "WITHDRAWAL_ADDRESS_WAITING",
          "COMPLIANCE_IDENTITY_REQUIRED",
          "COMPLIANCE_REVIEW_REQUIRED",
          "COMPLIANCE_BLOCKED",
          "COMPLIANCE_REQUEST_CHANGED",
          "COMPLIANCE_BACKLOG_FULL" ->
          code;
      default -> "CUSTOMER_NOT_ACTIVE";
    };
  }

  private ResponseEntity<?> await(OrderTicket ticket, String key) {
    try {
      var result = ticket.await(wait);
      return ResponseEntity.status(resultStatus(result)).body(result);
    } catch (TimeoutException error) {
      var trace = MdcScope.current();
      return ResponseEntity.accepted()
          .body(
              new OrderController.PendingResult(
                  "RESULT_PENDING",
                  key,
                  trace == null ? ticket.uuid() : trace.rootUuid(),
                  ticket.uuid()));
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new OrderApiException(HttpStatus.SERVICE_UNAVAILABLE, "COMMIT_RESULT_UNKNOWN", key);
    } catch (ExecutionException error) {
      if (error.getCause() instanceof OrderRequestException) {
        boolean conflict = "IDEMPOTENCY_KEY_CONFLICT".equals(error.getCause().getMessage());
        throw new OrderApiException(
            conflict ? HttpStatus.CONFLICT : HttpStatus.FORBIDDEN,
            conflict ? "IDEMPOTENCY_KEY_CONFLICT" : rejectionCode(error.getCause().getMessage()),
            key);
      }
      throw new OrderApiException(
          HttpStatus.SERVICE_UNAVAILABLE,
          error.getCause() instanceof TradingUnavailableException
              ? error.getCause().getMessage()
              : "COMMIT_RESULT_UNKNOWN",
          key);
    }
  }
}
