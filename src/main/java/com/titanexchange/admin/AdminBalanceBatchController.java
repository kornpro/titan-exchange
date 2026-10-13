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
public class AdminBalanceBatchController {
  private final BalanceBatchMapper mapper;
  private final boolean enabled;

  public AdminBalanceBatchController(
      BalanceBatchMapper mapper, @Value("${titan.reconciliation.enabled:false}") boolean enabled) {
    this.mapper = mapper;
    this.enabled = enabled;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping("/admin/reconciliation/batches")
  String history(
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) Instant afterTime,
      @RequestParam(required = false) UUID afterId,
      Model model) {
    if (to == null) to = Instant.now().truncatedTo(ChronoUnit.MICROS);
    if (from == null) from = to.minus(1, ChronoUnit.DAYS);
    if (!from.isBefore(to)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0
        || from.getNano() % 1000 != 0
        || to.getNano() % 1000 != 0
        || (afterTime == null) != (afterId == null)
        || (afterTime != null
            && (afterTime.getNano() % 1000 != 0
                || afterTime.isBefore(from)
                || !afterTime.isBefore(to))))
      throw new IllegalArgumentException("기간과 다음 위치를 확인하세요.");
    var rows = mapper.history(from, to, afterTime, afterId == null ? null : afterId.toString());
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("rows", page);
    model.addAttribute("next", rows.size() > 50 ? page.getLast() : null);
    model.addAttribute("from", from);
    model.addAttribute("to", to);
    model.addAttribute("enabled", enabled);
    return "admin/balance-batches";
  }

  @GetMapping("/admin/reconciliation/batch")
  String detail(
      @RequestParam UUID id,
      @RequestParam(required = false) UUID afterAccount,
      @RequestParam(required = false) String afterAsset,
      Model model,
      HttpServletResponse response) {
    if ((afterAccount == null) != (afterAsset == null)
        || (afterAsset != null && !afterAsset.matches("[A-Z0-9]{2,20}")))
      throw new IllegalArgumentException("다음 위치를 확인하세요.");
    var batch = mapper.find(id.toString());
    if (batch == null) {
      response.setStatus(404);
      model.addAttribute("message", "정기 점검 이력이 없습니다.");
      return "admin/error";
    }
    var rows =
        mapper.issues(
            id.toString(), afterAccount == null ? null : afterAccount.toString(), afterAsset);
    var page = rows.subList(0, Math.min(50, rows.size()));
    model.addAttribute("batch", batch);
    model.addAttribute("rows", page);
    model.addAttribute("next", rows.size() > 50 ? page.getLast() : null);
    return "admin/balance-batch";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  String invalid(Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "UUID와 조회 기간(최대 31일), 다음 페이지 위치를 확인하세요.");
    return "admin/error";
  }

  @ExceptionHandler(org.springframework.dao.DataAccessException.class)
  String unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute("message", "점검 이력을 읽지 못했습니다. 정상 판정이 아닙니다.");
    return "admin/error";
  }
}
