package com.titanexchange.admin;

import com.titanexchange.api.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
@RequestMapping("/admin/deposits")
public class AdminDepositController {
  private final AdminAuditMapper identities;
  private final DepositQueryMapper mapper;
  private final DepositQueryService query;

  public AdminDepositController(
      AdminAuditMapper identities, DepositQueryMapper mapper, DepositQueryService query) {
    this.identities = identities;
    this.mapper = mapper;
    this.query = query;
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
    return "admin/deposits";
  }

  @GetMapping("/{id}")
  String detail(
      @PathVariable UUID id,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    var row = mapper.detail(id, actor(request), true);
    if (row == null) {
      response.setStatus(404);
      model.addAttribute("message", "입금을 찾을 수 없습니다.");
      return "admin/error";
    }
    model.addAttribute("deposit", row);
    return "admin/deposit";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalid(Exception error, HttpServletResponse response, Model model) {
    response.setStatus(400);
    model.addAttribute("message", "입금 ID·기간(최대 31일)·검색 조건을 확인하세요.");
    return "admin/error";
  }
}
