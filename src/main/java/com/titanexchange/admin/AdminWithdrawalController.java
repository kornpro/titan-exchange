package com.titanexchange.admin;

import com.titanexchange.api.*;
import com.titanexchange.common.JsonSupport;
import com.titanexchange.trading.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
@RequestMapping("/admin/withdrawals")
public class AdminWithdrawalController {
  private final TradingEngine engine;
  private final AdminAuditMapper identities;
  private final WithdrawalQueryMapper mapper;
  private final WithdrawalQueryService query;
  private final Duration wait;
  private final AdminWithdrawalHistoryMapper historyMapper;
  private final AdminWithdrawalHistory history;
  private final JsonMapper json = JsonSupport.mapper();

  public AdminWithdrawalController(
      TradingEngine engine,
      AdminAuditMapper identities,
      WithdrawalQueryMapper mapper,
      WithdrawalQueryService query,
      AdminWithdrawalHistoryMapper historyMapper,
      AdminWithdrawalHistory history,
      @Value("${titan.trading.response-wait-millis:2000}") long millis) {
    this.engine = engine;
    this.identities = identities;
    this.mapper = mapper;
    this.query = query;
    this.historyMapper = historyMapper;
    this.history = history;
    wait = Duration.ofMillis(millis);
  }

  @ModelAttribute("adminAccess")
  AdminAccess access(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  private UUID actor(HttpServletRequest request) {
    return UUID.fromString(identities.principalId(access(request).id()));
  }

  @GetMapping
  String list(
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String cursor,
      HttpServletRequest request,
      Model model) {
    if (to == null) to = Instant.now().truncatedTo(ChronoUnit.MICROS);
    if (from == null) from = to.minus(Duration.ofDays(1));
    if (status != null && status.isBlank()) status = null;
    model.addAttribute("page", query.page(actor(request), true, from, to, status, cursor));
    model.addAttribute("from", from);
    model.addAttribute("to", to);
    model.addAttribute("status", status);
    return "admin/withdrawals";
  }

  @GetMapping("/{id}")
  String detail(
      @PathVariable UUID id,
      @RequestParam(required = false) Integer before,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    var row = mapper.detail(id, actor(request), true);
    if (row == null) {
      response.setStatus(404);
      model.addAttribute("message", "출금을 찾을 수 없습니다.");
      return "admin/error";
    }
    model.addAttribute("withdrawal", row);
    model.addAttribute("transfer", historyMapper.transfer(id));
    model.addAttribute("miningFee", historyMapper.miningFee(id));
    model.addAttribute("attempts", history.page(id, before));
    model.addAttribute("before", before);
    model.addAttribute("requestId", UUID.randomUUID().toString());
    return "admin/withdrawal";
  }

  @PostMapping({"/{id}/approve", "/{id}/reject"})
  String decide(
      @PathVariable UUID id,
      @RequestParam String requestId,
      @RequestParam String reason,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    var action =
        request.getRequestURI().endsWith("/approve")
            ? AdminWithdrawalDecision.Action.APPROVE
            : AdminWithdrawalDecision.Action.REJECT;
    var ticket =
        engine.submit(
            new AdminWithdrawalDecision(
                actor(request),
                requestId,
                id,
                UUID.fromString(access(request).id()),
                action,
                reason,
                request.getRemoteAddr()));
    model.addAttribute("requestId", requestId);
    try {
      var result = ticket.await(wait);
      model.addAttribute("result", result);
      response.setStatus(WithdrawalController.resultStatus(result));
    } catch (TimeoutException error) {
      response.setStatus(202);
      model.addAttribute("message", "처리 중입니다. 같은 요청 ID로 결과를 조회하세요. 새로운 요청을 만들지 마세요.");
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      response.setStatus(503);
      model.addAttribute("message", "결과를 확인하지 못했습니다. 기존 요청 ID로 조회하세요.");
    } catch (ExecutionException error) {
      response.setStatus(
          error.getCause() instanceof OrderRequestException
              ? ("IDEMPOTENCY_KEY_CONFLICT".equals(error.getCause().getMessage()) ? 409 : 403)
              : 503);
      model.addAttribute("message", "권한·요청 내용 또는 처리 상태를 확인하세요. 같은 요청 ID로 결과를 조회하세요.");
    }
    return "admin/withdrawal-result";
  }

  @GetMapping("/result")
  String result(
      @RequestParam String requestId,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    if (requestId.isBlank() || requestId.length() > 128) throw new IllegalArgumentException();
    model.addAttribute("requestId", requestId);
    String body = mapper.result(actor(request), requestId, true);
    if (body == null) {
      response.setStatus(404);
      model.addAttribute("message", "아직 확정 결과가 없습니다. 실행 중일 수 있으므로 새 요청을 만들지 마세요.");
    } else model.addAttribute("result", json.readValue(body, OrderOutcome.class));
    return "admin/withdrawal-result";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalid(Exception error, HttpServletResponse response, Model model) {
    response.setStatus(400);
    model.addAttribute("message", "요청 ID·사유·출금 ID·기간(최대 31일)·검색 조건을 확인하세요.");
    return "admin/error";
  }
}
