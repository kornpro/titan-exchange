package com.titanexchange.admin;

import com.titanexchange.reconciliation.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
@RequestMapping("/admin/reconciliation/balance")
public class AdminBalanceCheckController {
  private final BalanceCheckService service;
  private final BalanceRunService runs;
  private final BalanceRunMapper reports;

  public AdminBalanceCheckController(
      BalanceCheckService service, BalanceRunService runs, BalanceRunMapper reports) {
    this.service = service;
    this.runs = runs;
    this.reports = reports;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping
  String check(
      @RequestParam(required = false) UUID accountId,
      @RequestParam(required = false) String asset,
      Model model,
      HttpServletResponse response) {
    model.addAttribute("requestId", UUID.randomUUID());
    model.addAttribute("accountId", accountId);
    model.addAttribute("asset", asset);
    if (accountId != null || asset != null) {
      var result = service.check(accountId, asset);
      model.addAttribute("result", result);
      if (result == null) {
        response.setStatus(404);
        model.addAttribute("message", "해당 계정·자산의 잔고가 없습니다.");
      }
    }
    return "admin/balance-check";
  }

  @PostMapping("/runs")
  String save(
      @RequestParam UUID accountId,
      @RequestParam String asset,
      @RequestParam UUID requestId,
      @ModelAttribute("adminAccess") AdminAccess access) {
    var saved = runs.save(UUID.fromString(access.id()), requestId, accountId, asset);
    return "redirect:/admin/reconciliation/balance/run?id=" + saved.id();
  }

  @GetMapping("/run")
  String report(@RequestParam UUID id, Model model, HttpServletResponse response) {
    var run = reports.find(id);
    if (run == null) {
      response.setStatus(404);
      model.addAttribute("message", "저장된 점검 결과가 없습니다.");
      return "admin/error";
    }
    model.addAttribute("run", run);
    model.addAttribute("result", run.result());
    model.addAttribute("accountId", run.accountId());
    model.addAttribute("asset", run.asset());
    return "admin/balance-check";
  }

  @GetMapping("/runs")
  String history(
      @RequestParam UUID accountId,
      @RequestParam String asset,
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) Instant afterTime,
      @RequestParam(required = false) UUID afterId,
      Model model) {
    if (to == null) to = Instant.now().truncatedTo(ChronoUnit.MICROS);
    if (from == null) from = to.minus(1, ChronoUnit.DAYS);
    var search = new BalanceRunSearch(accountId, asset, from, to, afterTime, afterId);
    var rows = reports.history(search);
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("search", search);
    model.addAttribute("rows", page);
    model.addAttribute("next", rows.size() > 50 ? page.getLast() : null);
    return "admin/balance-runs";
  }

  @ExceptionHandler(BalanceRunService.Conflict.class)
  String conflict(Model model, HttpServletResponse response) {
    response.setStatus(409);
    model.addAttribute("message", "같은 요청 ID를 다른 계정·자산에 사용할 수 없습니다. 점검 화면에서 새로 요청하세요.");
    return "admin/error";
  }

  @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
  String forbidden(Model model, HttpServletResponse response) {
    response.setStatus(403);
    model.addAttribute("message", "점검 결과를 저장할 권한이 없습니다.");
    return "admin/error";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalid(Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "계정·요청 ID는 UUID, 자산은 영문 대문자·숫자 2~20자, 조회 기간은 최대 31일로 입력하세요.");
    return "admin/error";
  }

  @ExceptionHandler({
    DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  String unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute(
        "message", "점검 또는 저장 결과를 확인하지 못했습니다. 정상 판정이 아닙니다. 저장 요청은 같은 요청 ID로 재시도하거나 이력에서 확인하세요.");
    return "admin/error";
  }
}
