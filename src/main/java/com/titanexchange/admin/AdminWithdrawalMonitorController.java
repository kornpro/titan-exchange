package com.titanexchange.admin;

import com.titanexchange.withdrawal.WithdrawalMonitorMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminWithdrawalMonitorController {
  private final WithdrawalMonitorMapper mapper;
  private final int staleSeconds;
  private final boolean alertsEnabled;

  public AdminWithdrawalMonitorController(
      WithdrawalMonitorMapper mapper,
      @Value("${titan.reconciliation.stale-seconds:300}") int staleSeconds,
      @Value("${titan.alerts.enabled:false}") boolean alertsEnabled) {
    if (staleSeconds < 60) throw new IllegalArgumentException("정체 판단은 60초 이상입니다.");
    this.mapper = mapper;
    this.staleSeconds = staleSeconds;
    this.alertsEnabled = alertsEnabled;
  }

  @GetMapping("/admin/withdrawals/attention")
  @Transactional(readOnly = true, timeout = 5)
  public String attention(HttpServletRequest request, Model model) {
    model.addAttribute("adminAccess", request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE));
    model.addAttribute("issues", mapper.issues(staleSeconds));
    model.addAttribute("staleSeconds", staleSeconds);
    model.addAttribute("alertsEnabled", alertsEnabled);
    return "admin/withdrawal-attention";
  }
}
