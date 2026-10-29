package com.titanexchange.admin;

import com.titanexchange.bitcoin.BitcoinWalletCheckService;
import com.titanexchange.bitcoin.BitcoinWalletHistoryMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminBitcoinWalletController {
  private static final int PAGE_SIZE = 50;

  private final BitcoinWalletHistoryMapper history;
  private final ObjectProvider<BitcoinWalletCheckService> service;

  public AdminBitcoinWalletController(
      ObjectProvider<BitcoinWalletCheckService> service, BitcoinWalletHistoryMapper history) {
    this.service = service;
    this.history = history;
  }

  @GetMapping("/admin/reconciliation/bitcoin-wallet/history")
  String history(
      @RequestParam(required = false) Long before, HttpServletRequest request, Model model) {
    if (before != null && before <= 0) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    var rows = history.page(before);
    boolean hasNext = rows.size() > PAGE_SIZE;
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    model.addAttribute("rows", hasNext ? rows.subList(0, PAGE_SIZE) : rows);
    model.addAttribute("nextBefore", hasNext ? rows.get(PAGE_SIZE - 1).sequence() : null);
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
