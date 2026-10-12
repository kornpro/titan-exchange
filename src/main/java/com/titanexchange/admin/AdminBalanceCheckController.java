package com.titanexchange.admin;

import com.titanexchange.reconciliation.BalanceCheckService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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

  public AdminBalanceCheckController(BalanceCheckService service) {
    this.service = service;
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

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalid(Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "계정 ID는 UUID, 자산 코드는 2~20자의 영문 대문자·숫자로 입력하세요.");
    return "admin/error";
  }

  @ExceptionHandler({
    DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  String unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute("message", "잔고 점검을 완료하지 못했습니다. 정상 판정이 아닙니다. 잠시 후 다시 조회하세요.");
    return "admin/error";
  }
}
