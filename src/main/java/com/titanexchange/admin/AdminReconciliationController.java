package com.titanexchange.admin;

import com.titanexchange.reconciliation.OrderCheckService;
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
@RequestMapping("/admin/reconciliation")
public class AdminReconciliationController {
  private final OrderCheckService service;

  public AdminReconciliationController(OrderCheckService service) {
    this.service = service;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping
  String check(
      @RequestParam(required = false) UUID orderId, Model model, HttpServletResponse response) {
    model.addAttribute("orderId", orderId);
    if (orderId != null) {
      var result = service.check(orderId);
      model.addAttribute("result", result);
      if (result == null) {
        response.setStatus(404);
        model.addAttribute("message", "해당 주문을 찾을 수 없습니다.");
      }
    }
    return "admin/reconciliation";
  }

  @ExceptionHandler(
      org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
  String invalid(Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "주문 ID는 UUID 형식으로 입력하세요.");
    return "admin/error";
  }

  @ExceptionHandler({
    DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  String unavailable(Model model, HttpServletResponse response) {
    response.setStatus(503);
    model.addAttribute("message", "점검을 완료하지 못했습니다. 잠시 후 다시 조회하세요. 정상 판정이 아닙니다.");
    return "admin/error";
  }
}
