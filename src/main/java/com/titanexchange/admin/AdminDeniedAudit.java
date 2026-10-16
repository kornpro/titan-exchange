package com.titanexchange.admin;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.trading.AdminCancelOrder;
import com.titanexchange.trading.AdminMarketChange;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 거래 큐에 들어오기 전에 거절된 관리자 변경 시도를 별도로 기록합니다. */
@Component
public class AdminDeniedAudit {
  private final AdminAuthorization authorization;
  private final AdminAuditMapper mapper;
  private final AdminAuditService audit;
  private final AdminOutboxService outbox;
  private final com.titanexchange.trading.WithdrawalProcessor withdrawals;

  public AdminDeniedAudit(
      AdminAuthorization authorization,
      AdminAuditMapper mapper,
      AdminAuditService audit,
      AdminOutboxService outbox,
      com.titanexchange.trading.WithdrawalProcessor withdrawals) {
    this.authorization = authorization;
    this.mapper = mapper;
    this.audit = audit;
    this.outbox = outbox;
    this.withdrawals = withdrawals;
  }

  public void record(HttpServletRequest request) {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    if (!request.getMethod().equals("POST")
        || !(path.matches("/admin/orders/[0-9a-fA-F-]{36}/cancel")
            || path.matches("/admin/markets/[0-9a-fA-F-]{36}/(pause|resume)")
            || path.matches("/admin/withdrawals/[0-9a-fA-F-]{36}/(approve|reject)")
            || path.matches("/admin/outbox/[0-9a-fA-F-]{36}/retry"))) return;
    try {
      var admin = authorization.load(SecurityContextHolder.getContext().getAuthentication());
      // 익명 요청은 관리자 행동으로 가장하지 않으며 기존 HTTP 보안 로그로 확인합니다.
      if (admin == null) return;
      UUID targetId = UUID.fromString(path.split("/")[3]);
      String reason = request.getParameter("reason");
      if (reason == null || reason.isBlank()) reason = "[변경 사유 누락]";
      if (reason.length() > 1000) reason = reason.substring(0, 1000);
      TraceContext trace = MdcScope.current();
      if (trace == null) trace = TraceContext.root();
      if (path.startsWith("/admin/withdrawals/")) {
        var action =
            path.endsWith("/approve")
                ? com.titanexchange.trading.AdminWithdrawalDecision.Action.APPROVE
                : com.titanexchange.trading.AdminWithdrawalDecision.Action.REJECT;
        var command =
            new com.titanexchange.trading.AdminWithdrawalDecision(
                UUID.fromString(mapper.principalId(admin.id())),
                UUID.randomUUID().toString(),
                targetId,
                UUID.fromString(admin.id()),
                action,
                reason,
                request.getRemoteAddr());
        withdrawals.failed(command, trace, "HTTP_ACCESS_DENIED", false);
      } else if (path.startsWith("/admin/outbox/")) {
        outbox.recordFailure(
            UUID.fromString(admin.id()),
            targetId,
            reason,
            request.getRemoteAddr(),
            trace,
            "HTTP_ACCESS_DENIED",
            false);
      } else if (path.startsWith("/admin/markets/")) {
        var action =
            path.endsWith("/pause")
                ? AdminMarketChange.Action.PAUSE
                : AdminMarketChange.Action.RESUME;
        var command =
            new AdminMarketChange(
                UUID.fromString(mapper.principalId(admin.id())),
                UUID.randomUUID().toString(),
                targetId,
                UUID.fromString(admin.id()),
                action,
                reason,
                request.getRemoteAddr());
        audit.marketFailed(command, trace, "HTTP_ACCESS_DENIED", false);
      } else {
        var command =
            new AdminCancelOrder(
                UUID.fromString(mapper.principalId(admin.id())),
                UUID.randomUUID().toString(),
                targetId,
                UUID.fromString(admin.id()),
                reason,
                request.getRemoteAddr());
        audit.failed(command, trace, "HTTP_ACCESS_DENIED", false);
      }
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(AdminDeniedAudit.class).error("ADMIN_DENIED_AUDIT_FAILED");
    }
  }
}
