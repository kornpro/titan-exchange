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
  private final ObjectProvider<BitcoinWalletCheckService> service;

  public AdminBitcoinWalletController(ObjectProvider<BitcoinWalletCheckService> service) {
    this.service = service;
  }

  @GetMapping("/admin/reconciliation/bitcoin-wallet")
  String check(HttpServletRequest request, Model model) {
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    var checker = service.getIfAvailable();
    model.addAttribute("result", checker == null ? null : checker.check());
    return "admin/bitcoin-wallet";
  }
}
