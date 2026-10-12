package com.titanexchange.admin;

import com.titanexchange.logging.TraceContext;
import com.titanexchange.trading.AdminCancelOrder;
import com.titanexchange.trading.AdminMarketChange;
import com.titanexchange.trading.TradingRows;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AdminAuditService {
  private final AdminAuditMapper mapper;
  private final TransactionTemplate separateTransaction;

  public AdminAuditService(AdminAuditMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    separateTransaction = new TransactionTemplate(manager);
    separateTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    separateTransaction.setTimeout(5);
  }

  public boolean canCancel(AdminCancelOrder request) {
    return mapper.canCancel(request.adminId(), request.actorId());
  }

  public String orderAccount(UUID orderId) {
    return mapper.orderAccount(orderId);
  }

  public String snapshot(UUID orderId) {
    return mapper.orderSnapshot(orderId);
  }

  /** 호출자의 거래 트랜잭션에 참여합니다. 기록 실패 시 취소·잔고·원장도 롤백됩니다. */
  public void committed(
      AdminCancelOrder request,
      TradingRows.Command command,
      String before,
      String code,
      boolean succeeded) {
    mapper.insert(
        new AdminAuditRow(
            command.recordedAt(),
            UUID.randomUUID(),
            request.adminId(),
            command.id(),
            request.orderId().toString(),
            request.reason(),
            succeeded ? "SUCCEEDED" : "REJECTED",
            before,
            snapshot(request.orderId()),
            succeeded ? null : code,
            command.rootUuid(),
            command.executionUuid(),
            command.parentUuid(),
            request.clientIp()));
  }

  /** 확정 거래와 구분한 실행 시도 기록입니다. 커밋 여부를 모르면 UNKNOWN으로 남깁니다. */
  public void failed(AdminCancelOrder request, TraceContext trace, String code, boolean unknown) {
    try {
      separateTransaction.executeWithoutResult(
          status ->
              mapper.insert(
                  new AdminAuditRow(
                      Instant.now(),
                      UUID.randomUUID(),
                      request.adminId(),
                      null,
                      request.orderId().toString(),
                      request.reason(),
                      unknown ? "UNKNOWN" : "REJECTED",
                      null,
                      null,
                      code,
                      UUID.fromString(trace.rootUuid()),
                      UUID.fromString(trace.uuid()),
                      trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
                      request.clientIp())));
    } catch (RuntimeException error) {
      // DB 장애 중에는 별도 감사 저장도 실패할 수 있으므로 운영 로그를 남깁니다.
      LoggerFactory.getLogger(AdminAuditService.class)
          .error(
              "ADMIN_AUDIT_WRITE_FAILED admin_id={} order_id={} code={}",
              request.adminId(),
              request.orderId(),
              code);
    }
  }

  public void marketCommitted(
      AdminMarketChange request,
      TradingRows.Command command,
      String before,
      String after,
      String code,
      boolean succeeded) {
    mapper.insert(
        new AdminAuditRow(
            command.recordedAt(),
            UUID.randomUUID(),
            request.adminId(),
            command.id(),
            request.marketId().toString(),
            request.reason(),
            succeeded ? "SUCCEEDED" : "REJECTED",
            marketSnapshot(before),
            marketSnapshot(after),
            succeeded ? null : code,
            command.rootUuid(),
            command.executionUuid(),
            command.parentUuid(),
            request.clientIp(),
            request.action().permission(),
            "MARKET"));
  }

  public void marketFailed(
      AdminMarketChange request, TraceContext trace, String code, boolean unknown) {
    try {
      separateTransaction.executeWithoutResult(
          status ->
              mapper.insert(
                  new AdminAuditRow(
                      Instant.now(),
                      UUID.randomUUID(),
                      request.adminId(),
                      null,
                      request.marketId().toString(),
                      request.reason(),
                      unknown ? "UNKNOWN" : "REJECTED",
                      null,
                      null,
                      code,
                      UUID.fromString(trace.rootUuid()),
                      UUID.fromString(trace.uuid()),
                      trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
                      request.clientIp(),
                      request.action().permission(),
                      "MARKET")));
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(AdminAuditService.class)
          .error(
              "ADMIN_AUDIT_WRITE_FAILED admin_id={} market_id={} code={}",
              request.adminId(),
              request.marketId(),
              code);
    }
  }

  private String marketSnapshot(String status) {
    if (status == null) return null;
    return tools.jackson.databind.json.JsonMapper.builder()
        .build()
        .writeValueAsString(java.util.Map.of("status", status));
  }
}
