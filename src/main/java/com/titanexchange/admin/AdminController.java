package com.titanexchange.admin;

import com.titanexchange.market.MarketQueryService;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
@RequestMapping("/admin")
public class AdminController {
  private final MarketQueryService markets;
  private final AdminMapper mapper;
  private final com.titanexchange.reconciliation.BalanceOverviewService overview;

  public AdminController(
      MarketQueryService markets,
      AdminMapper mapper,
      com.titanexchange.reconciliation.BalanceOverviewService overview) {
    this.markets = markets;
    this.mapper = mapper;
    this.overview = overview;
  }

  @ModelAttribute("adminAccess")
  AdminAccess currentAdmin(jakarta.servlet.http.HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping("/login")
  String login() {
    return "admin/login";
  }

  @GetMapping({"", "/"})
  String home(
      @ModelAttribute("adminAccess") AdminAccess access,
      Model model,
      HttpServletResponse response) {
    if (access.can("RECONCILIATION_READ")) {
      try {
        model.addAttribute("overview", overview.read());
      } catch (org.springframework.dao.DataAccessException
          | org.springframework.transaction.TransactionException error) {
        response.setStatus(503);
        model.addAttribute("overviewUnavailable", true);
      }
    }
    return "admin/home";
  }

  @GetMapping("/markets")
  String markets(
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int size,
      Model model) {
    model.addAttribute("page", markets.findPage(cursor, size));
    model.addAttribute("size", size);
    return "admin/markets";
  }

  @GetMapping("/orders")
  String order(
      @RequestParam(required = false) UUID orderId, Model model, HttpServletResponse response) {
    model.addAttribute("orderId", orderId);
    model.addAttribute("cancelRequestId", UUID.randomUUID().toString());
    if (orderId != null) {
      var order = mapper.findOrder(orderId);
      model.addAttribute("order", order);
      if (order == null) {
        response.setStatus(404);
        model.addAttribute("message", "해당 주문을 찾을 수 없습니다.");
      }
    }
    return "admin/orders";
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  String invalidInput(Exception error, Model model, HttpServletResponse response) {
    response.setStatus(400);
    model.addAttribute("message", "입력 형식을 확인하세요. 주문 ID는 UUID, 페이지 크기는 1~200입니다.");
    return "admin/error";
  }
}
