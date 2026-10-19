package com.titanexchange.admin;

import com.titanexchange.reconciliation.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminTransferBatchController {
  private final TransferBatchService service;
  private final TransferBatchMapper mapper;
  private final boolean enabled;

  public AdminTransferBatchController(
      TransferBatchService service,
      TransferBatchMapper mapper,
      @Value("${titan.reconciliation.transfer-enabled:false}") boolean enabled) {
    this.service = service;
    this.mapper = mapper;
    this.enabled = enabled;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping("/admin/reconciliation/transfer-batches")
  String history(
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) Instant afterTime,
      @RequestParam(required = false) UUID afterId,
      Model model) {
    if (to == null) to = Instant.now().truncatedTo(ChronoUnit.MICROS);
    if (from == null) from = to.minus(1, ChronoUnit.DAYS);
    var search = new TransferBatchSearch(from, to, afterTime, afterId);
    var rows = mapper.history(search);
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("rows", page);
    model.addAttribute("next", rows.size() > 50 ? page.getLast() : null);
    model.addAttribute("search", search);
    model.addAttribute("requestId", UUID.randomUUID());
    model.addAttribute("enabled", enabled);
    return "admin/transfer-batches";
  }

  @PostMapping("/admin/reconciliation/transfer-batches")
  String start(
      @RequestParam UUID requestId,
      @RequestParam String kind,
      @RequestParam Instant from,
      @RequestParam Instant to,
      @ModelAttribute("adminAccess") AdminAccess access) {
    var batch = service.start(UUID.fromString(access.id()), requestId, kind, from, to);
    return "redirect:/admin/reconciliation/transfer-batch?id=" + batch.id();
  }

  @GetMapping("/admin/reconciliation/transfer-batch")
  String detail(
      @RequestParam UUID id,
      @RequestParam(required = false) Instant afterTime,
      @RequestParam(required = false) UUID afterId,
      @RequestParam(defaultValue = "false") boolean issuesOnly,
      Model model,
      HttpServletResponse response) {
    var batch = mapper.find(id);
    if (batch == null) {
      response.setStatus(404);
      model.addAttribute("message", "입출금 점검 회차가 없습니다.");
      return "admin/error";
    }
    new TransferBatchSearch(batch.fromTime(), batch.toTime(), afterTime, afterId);
    var rows = mapper.results(id, afterTime, afterId, issuesOnly);
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("batch", batch);
    model.addAttribute("rows", page);
    model.addAttribute("next", rows.size() > 50 ? page.getLast() : null);
    model.addAttribute("issuesOnly", issuesOnly);
    model.addAttribute("enabled", enabled);
    return "admin/transfer-batch";
  }

  @ExceptionHandler(TransferBatchService.Conflict.class)
  String conflict(Model model, HttpServletResponse response) {
    response.setStatus(409);
    model.addAttribute("message", "같은 요청 ID를 다른 구분·기간에 사용할 수 없습니다.");
    return "admin/error";
  }

  @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
  String forbidden(Model model, HttpServletResponse response) {
    response.setStatus(403);
    model.addAttribute("message", "일괄 점검을 요청할 권한이 없습니다.");
    return "admin/error";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  String invalid(Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute(
        "message", "입출금 구분, UUID, 최대 31일의 UTC 기간과 다음 위치를 확인하세요. 실행 기간의 끝은 현재 이하여야 합니다.");
    return "admin/error";
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  String unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute(
        "message", "점검 요청·조회 결과를 확인하지 못했습니다. 같은 요청 ID로 재시도하거나 이력을 확인하세요. 정상 판정이 아닙니다.");
    return "admin/error";
  }
}
