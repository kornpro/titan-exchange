package com.titanexchange.admin;

import com.titanexchange.bitcoin.BitcoinWalletOpeningService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
@RequestMapping("/admin/reconciliation/bitcoin-wallet/opening")
public class AdminBitcoinOpeningController {
  private static final int PAGE_SIZE = 50;
  private final ObjectProvider<BitcoinWalletOpeningService> services;

  public AdminBitcoinOpeningController(ObjectProvider<BitcoinWalletOpeningService> services) {
    this.services = services;
  }

  @ModelAttribute("adminAccess")
  AdminAccess admin(HttpServletRequest request) {
    return (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
  }

  @GetMapping
  String page(@RequestParam(required = false) Long before, Model model) {
    var service = services.getIfAvailable();
    boolean available = service != null && service.available();
    model.addAttribute("available", available);
    if (available) {
      var current = service.current();
      var rows = service.history(before);
      model.addAttribute("current", current);
      model.addAttribute("configuredAmount", service.configuredAmount());
      model.addAttribute("requestId", UUID.randomUUID());
      model.addAttribute("previousId", current == null ? 0 : current.id());
      model.addAttribute("rows", rows.subList(0, Math.min(PAGE_SIZE, rows.size())));
      model.addAttribute(
          "nextBefore", rows.size() > PAGE_SIZE ? rows.get(PAGE_SIZE - 1).id() : null);
    }
    return "admin/bitcoin-wallet-opening";
  }

  @PostMapping
  String save(
      @RequestParam UUID requestId,
      @RequestParam long previousId,
      @RequestParam String amount,
      @RequestParam String evidence,
      @RequestParam String reason,
      @RequestParam(defaultValue = "false") boolean confirmed,
      @ModelAttribute("adminAccess") AdminAccess access) {
    var service = services.getIfAvailable();
    if (service == null) throw new IllegalArgumentException("Bitcoin 연결 설정이 필요합니다.");
    service.save(
        UUID.fromString(access.id()), requestId, previousId, amount, evidence, reason, confirmed);
    return "redirect:/admin/reconciliation/bitcoin-wallet/opening?saved";
  }

  @ExceptionHandler(BitcoinWalletOpeningService.Conflict.class)
  String conflict(Model model, HttpServletResponse response) {
    return error(
        model, response, 409, "다른 설정이 먼저 저장되었거나 같은 요청 번호의 내용이 달라졌습니다. 설정 화면을 새로 열고 이력을 확인하세요.");
  }

  @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
  String denied(Model model, HttpServletResponse response) {
    return error(model, response, 403, "시작 자금을 저장할 권한이 없습니다.");
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  String invalid(Model model, HttpServletResponse response) {
    return error(
        model,
        response,
        400,
        "0 이상의 금액(소수 8자리까지), 근거(2000자까지), 이유(1000자까지)와 확인 표시가 필요합니다. 브라우저 뒤로 가기로 입력을 확인하세요.");
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  String unavailable(Model model, HttpServletResponse response) {
    return error(
        model, response, 503, "저장 결과를 확인하지 못했습니다. 이력을 먼저 확인하거나 브라우저 뒤로 가기로 같은 요청을 다시 보내세요.");
  }

  private String error(Model model, HttpServletResponse response, int status, String message) {
    response.setStatus(status);
    model.addAttribute("message", message);
    return "admin/error";
  }
}
