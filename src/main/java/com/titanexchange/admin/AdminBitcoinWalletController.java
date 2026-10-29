package com.titanexchange.admin;

import com.titanexchange.bitcoin.BitcoinWalletCheckService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminBitcoinWalletController {
  private final com.titanexchange.bitcoin.BitcoinWalletHistoryMapper history;
  private final ObjectProvider<BitcoinWalletCheckService> service;

  public AdminBitcoinWalletController(
      ObjectProvider<BitcoinWalletCheckService> service,
      com.titanexchange.bitcoin.BitcoinWalletHistoryMapper history) {
    this.service = service;
    this.history = history;
  }

  @GetMapping("/admin/reconciliation/bitcoin-wallet/history")
  String history(
      @org.springframework.web.bind.annotation.RequestParam(required = false) Long before,
      HttpServletRequest request,
      Model model) {
    if (before != null && before <= 0)
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST);
    var rows = history.page(before);
    boolean hasNext = rows.size() > 50;
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    model.addAttribute("rows", hasNext ? rows.subList(0, 50) : rows);
    model.addAttribute("nextBefore", hasNext ? rows.get(49).sequence() : null);
    return "admin/bitcoin-wallet-history";
  }

  @GetMapping("/admin/reconciliation/bitcoin-wallet")
  String check(HttpServletRequest request, Model model) {
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    var checker = service.getIfAvailable();
    model.addAttribute("result", checker == null ? null : checker.check());
    return "admin/bitcoin-wallet";
  }
}
