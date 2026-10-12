package com.titanexchange.admin;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.trading.AdminCancelOrder;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 거래 큐에 들어오기 전에 거절된 관리자 취소 시도를 별도로 기록합니다. */
@Component
public class AdminDeniedAudit {
  private final AdminAuthorization authorization;
  private final AdminAuditMapper mapper;
  private final AdminAuditService audit;

  public AdminDeniedAudit(
      AdminAuthorization authorization, AdminAuditMapper mapper, AdminAuditService audit) {
    this.authorization = authorization;
    this.mapper = mapper;
    this.audit = audit;
  }

  public void record(HttpServletRequest request) {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    if (!request.getMethod().equals("POST")
        || !path.matches("/admin/orders/[0-9a-fA-F-]{36}/cancel")) return;
    try {
      var admin = authorization.load(SecurityContextHolder.getContext().getAuthentication());
      // 익명 요청은 관리자 행동으로 가장하지 않으며 기존 HTTP 보안 로그로 확인합니다.
      if (admin == null) return;
      UUID orderId = UUID.fromString(path.split("/")[3]);
      String reason = request.getParameter("reason");
      if (reason == null || reason.isBlank()) reason = "[취소 사유 누락]";
      if (reason.length() > 1000) reason = reason.substring(0, 1000);
      var command =
          new AdminCancelOrder(
              UUID.fromString(mapper.principalId(admin.id())),
              UUID.randomUUID().toString(),
              orderId,
              UUID.fromString(admin.id()),
              reason,
              request.getRemoteAddr());
      TraceContext trace = MdcScope.current();
      audit.failed(
          command, trace == null ? TraceContext.root() : trace, "HTTP_ACCESS_DENIED", false);
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(AdminDeniedAudit.class).error("ADMIN_DENIED_AUDIT_FAILED");
    }
  }
}
