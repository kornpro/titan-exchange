package com.titanexchange.trading;

import com.titanexchange.admin.AdminAuditMapper;
import com.titanexchange.admin.AdminAuditRow;
import com.titanexchange.common.JsonSupport;
import com.titanexchange.compliance.ComplianceGate;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.withdrawalsecurity.WithdrawalAddressService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 출금 명령의 인증·중복 방지·결과 기록을 담당합니다. 금액 변경은 기존 거래 트랜잭션에 참여합니다. */
@Component
public class WithdrawalProcessor {
  private final ComplianceGate compliance;
  private final WithdrawalAddressService addressSecurity;
  private final TradingMapper trading;
  private final WithdrawalTransferProcessor transfers;
  private final WithdrawalMapper withdrawals;
  private final LedgerWriter ledger;
  private final AdminAuditMapper audit;
  private final TransactionTemplate failureTransaction;
  private final JsonMapper json = JsonSupport.mapper();

  public WithdrawalProcessor(
      ComplianceGate compliance,
      WithdrawalAddressService addressSecurity,
      TradingMapper trading,
      WithdrawalTransferProcessor transfers,
      WithdrawalMapper withdrawals,
      LedgerWriter ledger,
      AdminAuditMapper audit,
      PlatformTransactionManager manager) {
    this.compliance = compliance;
    this.addressSecurity = addressSecurity;
    this.trading = trading;
    this.transfers = transfers;
    this.withdrawals = withdrawals;
    this.ledger = ledger;
    this.audit = audit;
    failureTransaction = new TransactionTemplate(manager);
    failureTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    failureTransaction.setTimeout(5);
  }

  private record Result(UUID id, String status, String code, boolean succeeded) {}

  CommittedOrder execute(
      TradingRequest request, TraceContext trace, Instant receivedAt, long sequence) {
    TradingRows.Customer customer = null;
    AdminWithdrawalDecision admin = null;
    String type;
    String payload;
    if (request instanceof ClaimWithdrawal || request instanceof ReportWithdrawal) {
      transfers.authorize(request.actorId());
      type = request instanceof ClaimWithdrawal ? "CLAIM_WITHDRAWAL" : "RECORD_WITHDRAWAL_RESULT";
      payload = json.writeValueAsString(request);
    } else if (request instanceof AdminWithdrawalDecision decision) {
      admin = decision;
      if (!withdrawals.canDecide(decision, decision.action().permission()))
        throw new OrderRequestException("ADMIN_PERMISSION_DENIED");
      type = decision.action().commandType();
      // 접속 IP가 바뀌어도 동일 업무 요청입니다. 사유·대상·동작은 고정합니다.
      payload =
          json.writeValueAsString(
              List.of(
                  decision.withdrawalId(),
                  decision.action(),
                  decision.reason(),
                  decision.adminId()));
    } else {
      customer = trading.findCustomer(request.actorId());
      if (customer == null) throw new OrderRequestException("CUSTOMER_REQUIRED");
      type = request instanceof RequestWithdrawal ? "REQUEST_WITHDRAWAL" : "CANCEL_WITHDRAWAL";
      payload = json.writeValueAsString(request);
    }
    String hash = digest(type + ":" + payload);
    var saved = trading.findCommand(request.actorId(), request.requestId());
    if (saved != null) {
      if (!hash.equals(saved.payloadHash()))
        throw new OrderRequestException("IDEMPOTENCY_KEY_CONFLICT");
      return new CommittedOrder(
          json.readValue(saved.responseBody(), OrderOutcome.class), null, null, sequence);
    }
    var command =
        new TradingRows.Command(
            UUID.randomUUID(),
            request.actorId(),
            request.requestId(),
            hash,
            Math.addExact(sequence, 1),
            UUID.fromString(trace.rootUuid()),
            UUID.fromString(trace.uuid()),
            trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
            receivedAt,
            Instant.now().truncatedTo(ChronoUnit.MICROS),
            type);
    org.slf4j.MDC.put("transaction.id", command.id().toString());
    org.slf4j.MDC.put("command.sequence", Long.toString(command.sequence()));
    trading.insertCommand(command, "WITHDRAWAL_PROCESSING", true);
    Result result;
    WithdrawalMapper.Row before = null;
    if (request instanceof ClaimWithdrawal claim) {
      var transfer = transfers.claim(claim, command);
      result = new Result(transfer.id(), transfer.status(), transfer.code(), transfer.succeeded());
    } else if (request instanceof ReportWithdrawal report) {
      var transfer = transfers.report(report, command);
      result = new Result(transfer.id(), transfer.status(), transfer.code(), transfer.succeeded());
    } else if (request instanceof RequestWithdrawal submission) {
      result = reserve(submission, customer, command);
    } else if (request instanceof CancelWithdrawal cancel) {
      before = withdrawals.findOwned(cancel.withdrawalId(), customer.id());
      result = change(before, "CANCELED", command, cancel.withdrawalId());
    } else {
      before = withdrawals.find(admin.withdrawalId());
      result = change(before, admin.action().targetStatus(), command, admin.withdrawalId());
    }
    if (withdrawals.finishCommand(command.id(), result.code(), result.succeeded()) != 1)
      throw new IllegalStateException("출금 결과 저장 실패");
    var outcome =
        new OrderOutcome(
            command.id(),
            result.code(),
            null,
            result.status(),
            null,
            null,
            null,
            command.rootUuid(),
            command.executionUuid(),
            null,
            null,
            result.id());
    trading.insertResult(command.id(), json.writeValueAsString(outcome));
    if (admin != null) {
      var after = withdrawals.find(admin.withdrawalId());
      audit.insert(
          auditRow(
              admin,
              command.id(),
              command.recordedAt(),
              trace,
              result.succeeded() ? "SUCCEEDED" : "REJECTED",
              result.succeeded() ? null : result.code(),
              before == null ? null : json.writeValueAsString(before),
              after == null ? null : json.writeValueAsString(after)));
    }
    if (trading.advanceEngine(command.sequence()) != 1)
      throw new IllegalStateException("엔진 순번 저장 실패");
    LoggerFactory.getLogger(WithdrawalProcessor.class)
        .info("WITHDRAWAL_RESULT_PREPARED withdrawal_id={} code={}", result.id(), result.code());
    return new CommittedOrder(outcome, null, null, command.sequence());
  }

  private Result reserve(
      RequestWithdrawal request, TradingRows.Customer customer, TradingRows.Command command) {
    if (!customer.status().equals("ACTIVE"))
      return new Result(null, null, "ACCOUNT_TRADING_BLOCKED", false);
    var rule = withdrawals.rule(request.asset());
    if (rule == null) return new Result(null, null, "WITHDRAWAL_DISABLED", false);
    if (request.amount().scale() > rule.decimalPlaces()
        || request.amount().compareTo(rule.minimum()) < 0
        || request.amount().compareTo(rule.maximum()) > 0)
      return new Result(null, null, "INVALID_WITHDRAWAL_AMOUNT", false);
    BigDecimal reserved = request.amount().add(rule.fee()).stripTrailingZeros();
    if (reserved.scale() > rule.decimalPlaces()
        || reserved.precision() - (long) reserved.scale() > 20)
      return new Result(null, null, "INVALID_WITHDRAWAL_RULE", false);
    addressSecurity.requireAllowed(request);
    compliance.require(
        request.actorId(),
        "WITHDRAWAL",
        request.requestId(),
        ComplianceGate.digest(json.writeValueAsString(List.of(request, rule))),
        request.asset(),
        request.amount());
    BigDecimal available = trading.available(customer.id(), request.asset());
    if (available == null || available.compareTo(reserved) < 0)
      return new Result(null, null, "INSUFFICIENT_BALANCE", false);
    ledger.post(
        command,
        1,
        "WITHDRAWAL_RESERVE",
        null,
        null,
        List.of(
            new LedgerWriter.Entry(
                customer.id(), request.asset(), LedgerWriter.Bucket.AVAILABLE, reserved.negate()),
            new LedgerWriter.Entry(
                customer.id(), request.asset(), LedgerWriter.Bucket.RESERVED, reserved)));
    UUID id = UUID.randomUUID();
    withdrawals.insert(id, customer.id(), request, rule, reserved, command);
    withdrawals.event(id, command, null, "REQUESTED");
    return new Result(id, "REQUESTED", "WITHDRAWAL_REQUESTED", true);
  }

  private Result change(
      WithdrawalMapper.Row row, String target, TradingRows.Command command, UUID requestedId) {
    if (row == null) return new Result(requestedId, null, "WITHDRAWAL_NOT_FOUND", false);
    if (!row.status().equals("REQUESTED"))
      return new Result(row.id(), row.status(), "WITHDRAWAL_STATE_CONFLICT", false);
    BigDecimal remaining = row.reservedAmount();
    if (!target.equals("APPROVED")) {
      ledger.post(
          command,
          1,
          "WITHDRAWAL_RELEASE",
          null,
          null,
          List.of(
              new LedgerWriter.Entry(
                  row.accountId(), row.asset(), LedgerWriter.Bucket.RESERVED, remaining.negate()),
              new LedgerWriter.Entry(
                  row.accountId(), row.asset(), LedgerWriter.Bucket.AVAILABLE, remaining)));
      remaining = BigDecimal.ZERO;
    }
    if (withdrawals.change(row.id(), target, remaining, command.id()) != 1)
      throw new IllegalStateException("출금 상태 변경 실패");
    withdrawals.event(row.id(), command, row.status(), target);
    return new Result(row.id(), target, "WITHDRAWAL_" + target, true);
  }

  /** 큐 거절·권한 거절·결과 불명확을 확정 변경과 분리해 기록합니다. */
  public void failed(
      AdminWithdrawalDecision request, TraceContext trace, String code, boolean unknown) {
    try {
      failureTransaction.executeWithoutResult(
          status ->
              audit.insert(
                  auditRow(
                      request,
                      null,
                      Instant.now(),
                      trace,
                      unknown ? "UNKNOWN" : "REJECTED",
                      code,
                      null,
                      null)));
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(WithdrawalProcessor.class)
          .error("WITHDRAWAL_AUDIT_WRITE_FAILED admin_id={} code={}", request.adminId(), code);
    }
  }

  private AdminAuditRow auditRow(
      AdminWithdrawalDecision request,
      UUID commandId,
      Instant at,
      TraceContext trace,
      String outcome,
      String error,
      String before,
      String after) {
    return new AdminAuditRow(
        at,
        UUID.randomUUID(),
        request.adminId(),
        commandId,
        request.withdrawalId().toString(),
        request.reason(),
        outcome,
        before,
        after,
        error,
        UUID.fromString(trace.rootUuid()),
        UUID.fromString(trace.uuid()),
        trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
        request.clientIp(),
        request.action().permission(),
        "WITHDRAWAL");
  }

  private String digest(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }
}
