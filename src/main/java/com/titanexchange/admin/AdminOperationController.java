package com.titanexchange.admin;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.MdcScope;
import com.titanexchange.trading.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@Controller
@RequestMapping("/admin")
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminOperationController {
  private final TradingEngine engine;
  private final AdminMarketMapper markets;
  private final AdminAuditMapper mapper;
  private final Duration wait;
  private final JsonMapper json = JsonSupport.mapper();

  public AdminOperationController(
      TradingEngine engine,
      AdminMarketMapper markets,
      AdminAuditMapper mapper,
      @Value("${titan.trading.response-wait-millis:2000}") long waitMillis) {
    this.engine = engine;
    this.markets = markets;
    this.mapper = mapper;
    this.wait = Duration.ofMillis(waitMillis);
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @PostMapping("/orders/{orderId}/cancel")
  String cancel(
      @PathVariable UUID orderId,
      @RequestParam String requestId,
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    AdminAccess admin = admin(request);
    var command =
        new AdminCancelOrder(
            UUID.fromString(mapper.principalId(admin.id())),
            requestId,
            orderId,
            UUID.fromString(admin.id()),
            reason,
            request.getRemoteAddr());
    var ticket = engine.submit(command);
    return awaitResult(ticket, requestId, response, model, "admin/cancel-result");
  }

  private String awaitResult(
      OrderTicket ticket,
      String requestId,
      HttpServletResponse response,
      Model model,
      String template) {
    var trace = MdcScope.current();
    model.addAttribute("attemptRoot", trace == null ? ticket.uuid() : trace.rootUuid());
    model.addAttribute("requestId", requestId);
    try {
      var result = ticket.await(wait);
      model.addAttribute("result", result);
      response.setStatus(
          switch (result.code()) {
            case "ORDER_NOT_FOUND", "MARKET_NOT_FOUND" -> 404;
            case "MARKET_NOT_READY" -> 422;
            default -> 200;
          });
    } catch (TimeoutException error) {
      response.setStatus(202);
      model.addAttribute("message", "처리 중입니다. 같은 요청 ID로 결과를 확인하세요. 새 요청을 만들지 마세요.");
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      response.setStatus(503);
      model.addAttribute("message", "결과를 확인하지 못했습니다. 요청 ID로 결과를 조회하세요.");
    } catch (ExecutionException error) {
      var cause = error.getCause();
      response.setStatus(
          cause instanceof OrderRequestException
              ? ("IDEMPOTENCY_KEY_CONFLICT".equals(cause.getMessage()) ? 409 : 403)
              : 503);
      model.addAttribute(
          "message",
          cause instanceof OrderRequestException
              ? "권한이 변경되었거나 같은 요청 ID의 내용이 다릅니다. 기존 결과를 확인하세요."
              : "처리 결과를 확인하지 못했습니다. 엔진 상태와 기존 결과를 확인하세요.");
    }
    return template;
  }

  @GetMapping("/cancel-result")
  String result(
      @RequestParam String requestId,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    if (requestId.isBlank() || requestId.length() > 128) throw new IllegalArgumentException();
    model.addAttribute("requestId", requestId);
    String body = mapper.findResult(UUID.fromString(admin(request).id()), requestId);
    if (body == null) {
      response.setStatus(404);
      model.addAttribute("message", "아직 확정 결과가 없습니다. 실행 중이거나 접수되지 않았을 수 있습니다.");
    } else model.addAttribute("result", json.readValue(body, OrderOutcome.class));
    return "admin/cancel-result";
  }

  @GetMapping("/market")
  String market(@RequestParam String symbol, Model model, HttpServletResponse response) {
    if (!symbol.matches("[A-Z0-9]{2,20}-[A-Z0-9]{2,20}")) throw new IllegalArgumentException();
    var market = markets.findBySymbol(symbol);
    if (market == null) {
      response.setStatus(404);
      model.addAttribute("message", "시장을 찾을 수 없습니다.");
      return "admin/error";
    }
    model.addAttribute("market", market);
    model.addAttribute("requestId", UUID.randomUUID().toString());
    return "admin/market";
  }

  @PostMapping({"/markets/{marketId}/pause", "/markets/{marketId}/resume"})
  String changeMarket(
      @PathVariable UUID marketId,
      @RequestParam String requestId,
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    var action =
        request.getRequestURI().endsWith("/pause")
            ? AdminMarketChange.Action.PAUSE
            : AdminMarketChange.Action.RESUME;
    var admin = admin(request);
    var command =
        new AdminMarketChange(
            UUID.fromString(mapper.principalId(admin.id())),
            requestId,
            marketId,
            UUID.fromString(admin.id()),
            action,
            reason,
            request.getRemoteAddr());
    return awaitResult(engine.submit(command), requestId, response, model, "admin/market-result");
  }

  @GetMapping("/market-result")
  String marketResult(
      @RequestParam String requestId,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    if (requestId.isBlank() || requestId.length() > 128) throw new IllegalArgumentException();
    model.addAttribute("requestId", requestId);
    String body = mapper.findMarketResult(UUID.fromString(admin(request).id()), requestId);
    if (body == null) {
      response.setStatus(404);
      model.addAttribute("message", "확정 결과가 없습니다. 아직 실행 중일 수 있습니다.");
    } else model.addAttribute("result", json.readValue(body, OrderOutcome.class));
    return "admin/market-result";
  }

  @GetMapping("/audit")
  String audit(
      @RequestParam(required = false) UUID rootUuid,
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) Instant afterTime,
      @RequestParam(required = false) UUID afterId,
      Model model) {
    if (to == null) to = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    if (from == null) from = to.minus(Duration.ofDays(1));
    model.addAttribute("rootUuid", rootUuid);
    model.addAttribute("from", from);
    model.addAttribute("to", to);
    if (rootUuid != null) {
      var rows = mapper.findByRoot(new AdminAuditSearch(rootUuid, from, to, afterTime, afterId));
      boolean more = rows.size() > 50;
      var page = rows.subList(0, Math.min(50, rows.size()));
      model.addAttribute("rows", page);
      if (more) model.addAttribute("next", page.getLast());
    }
    return "admin/audit";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalid(Exception error, Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "UUID・요청 ID(1~128자)・변경 사유(1~1000자)・기간(최대 31일)을 확인하세요.");
    return "admin/error";
  }
}
