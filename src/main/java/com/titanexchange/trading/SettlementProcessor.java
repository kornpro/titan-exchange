package com.titanexchange.trading;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.compliance.ComplianceGate;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.settlement.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 모든 금액 변경은 기존 엔진의 소유권·순번·원장 트랜잭션 안에서 수행합니다. */
@Component
public class SettlementProcessor {
  private final ComplianceGate compliance;
  private final TradingMapper trading;
  private final DepositMapper identities;
  private final SettlementMapper settlements;
  private final LedgerWriter ledger;
  private final String clearingSetting;
  private final String feeSetting;
  private final int maxPending;
  private final JsonMapper json = JsonSupport.mapper();

  public SettlementProcessor(
      ComplianceGate compliance,
      TradingMapper trading,
      DepositMapper identities,
      SettlementMapper settlements,
      LedgerWriter ledger,
      @Value("${titan.transfers.clearing-account-id:}") String clearing,
      @Value("${titan.trading.fee-account-id:}") String fee,
      @Value("${titan.settlement.max-pending-per-partner:1000}") int maxPending) {
    this.compliance = compliance;
    if (maxPending < 1 || maxPending > 10000)
      throw new IllegalArgumentException("파트너 미완료 정산 한도는 1~10000입니다.");
    this.maxPending = maxPending;
    this.trading = trading;
    this.identities = identities;
    this.settlements = settlements;
    this.ledger = ledger;
    this.clearingSetting = clearing;
    this.feeSetting = fee;
  }

  CommittedOrder execute(SettlementTask task, TraceContext trace, Instant received, long sequence) {
    authorize(task);
    String type =
        switch (task) {
          case SettlementTask.Create ignored -> "REQUEST_SETTLEMENT";
          case SettlementTask.Decision ignored -> "DECIDE_SETTLEMENT";
          case SettlementTask.Claim ignored -> "CLAIM_SETTLEMENT";
          case SettlementTask.Report ignored -> "REPORT_SETTLEMENT";
        };
    String hash = digest(type + ":" + json.writeValueAsString(task));
    var old = trading.findCommand(task.actorId(), task.requestId());
    if (old != null) {
      if (!old.payloadHash().equals(hash))
        throw new OrderRequestException("IDEMPOTENCY_KEY_CONFLICT");
      return new CommittedOrder(
          json.readValue(old.responseBody(), OrderOutcome.class), null, null, sequence);
    }
    var command =
        new TradingRows.Command(
            UUID.randomUUID(),
            task.actorId(),
            task.requestId(),
            hash,
            Math.addExact(sequence, 1),
            UUID.fromString(trace.rootUuid()),
            UUID.fromString(trace.uuid()),
            trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
            received,
            Instant.now().truncatedTo(ChronoUnit.MICROS),
            type);
    org.slf4j.MDC.put("transaction.id", command.id().toString());
    org.slf4j.MDC.put("command.sequence", Long.toString(command.sequence()));
    trading.insertCommand(command, "SETTLEMENT_RECORDED", true);
    UUID id =
        switch (task) {
          case SettlementTask.Create create -> create(create, command);
          case SettlementTask.Decision decision -> decide(decision, command);
          case SettlementTask.Claim claim -> claim(claim, command);
          case SettlementTask.Report report -> report(report, command);
        };
    var row = settlements.find(id);
    var outcome =
        new OrderOutcome(
            command.id(),
            "SETTLEMENT_" + row.status(),
            null,
            row.status(),
            null,
            null,
            null,
            command.rootUuid(),
            command.executionUuid(),
            null,
            null,
            null,
            id);
    identities.finishCommand(command.id(), outcome.code(), true);
    trading.insertResult(command.id(), json.writeValueAsString(outcome));
    if (trading.advanceEngine(command.sequence()) != 1)
      throw new IllegalStateException("정산 순번 기록 실패");
    org.slf4j.LoggerFactory.getLogger(getClass())
        .info("SETTLEMENT_RECORDED settlement_id={} status={}", id, row.status());
    return new CommittedOrder(outcome, null, null, command.sequence());
  }

  private void authorize(SettlementTask task) {
    if (task instanceof SettlementTask.Claim || task instanceof SettlementTask.Report) {
      require(identities.systemActor(task.actorId()), "SYSTEM_ACTOR_REQUIRED");
    } else if (task instanceof SettlementTask.Decision decision && decision.adminId() != null) {
      require(
          settlements.authorized(decision.adminId(), task.actorId()),
          "SETTLEMENT_PERMISSION_REQUIRED");
    } else {
      var customer = trading.findCustomer(task.actorId());
      require(customer != null && customer.status().equals("ACTIVE"), "CUSTOMER_NOT_ACTIVE");
      if (task instanceof SettlementTask.Decision decision)
        require(
            decision.action() == SettlementTask.Action.CANCEL, "SETTLEMENT_PERMISSION_REQUIRED");
    }
  }

  private UUID create(SettlementTask.Create task, TradingRows.Command command) {
    var p = settlements.profile(task.actorId(), task.asset());
    require(p != null, "SETTLEMENT_PROFILE_DISABLED");
    require(
        settlements.pendingCount(UUID.fromString(p.partnerId()), maxPending) < maxPending,
        "SETTLEMENT_BACKLOG_FULL");
    var amount = task.amount();
    var total = amount.add(p.fee());
    require(
        amount.scale() <= p.scale()
            && total.stripTrailingZeros().scale() <= p.scale()
            && total.precision() - total.scale() <= 20
            && amount.compareTo(p.minimum()) >= 0
            && amount.compareTo(p.maximum()) <= 0,
        "INVALID_SETTLEMENT_AMOUNT");
    ZonedDateTime now = command.recordedAt().atZone(ZoneId.of(p.zoneId()));
    Instant cutoff = now.toLocalDate().atTime(p.cutoff()).atZone(now.getZone()).toInstant();
    require(command.recordedAt().isBefore(cutoff), "SETTLEMENT_CUTOFF_CLOSED");
    compliance.require(
        task.actorId(),
        "SETTLEMENT",
        task.requestId(),
        ComplianceGate.digest(json.writeValueAsString(List.of(task, p))),
        task.asset(),
        task.amount());
    UUID account = UUID.fromString(p.accountId());
    BigDecimal available = trading.available(account, task.asset());
    require(available != null && available.compareTo(total) >= 0, "INSUFFICIENT_BALANCE");
    validateAccounts();
    ledger.post(
        command,
        1,
        "SETTLEMENT_RESERVE",
        null,
        null,
        List.of(
            entry(account, task.asset(), LedgerWriter.Bucket.AVAILABLE, total.negate()),
            entry(account, task.asset(), LedgerWriter.Bucket.RESERVED, total)));
    UUID id = UUID.randomUUID();
    settlements.insert(
        id,
        p,
        command,
        UUID.fromString(clearingSetting),
        UUID.fromString(feeSetting),
        amount,
        total,
        now.toLocalDate(),
        cutoff,
        now.toLocalDate().plusDays(1).atStartOfDay(now.getZone()).toInstant());
    return id;
  }

  private UUID decide(SettlementTask.Decision task, TradingRows.Command command) {
    var row = locked(task.settlementId());
    if (task.adminId() == null)
      require(
          task.actorId().toString().equals(settlements.actor(UUID.fromString(row.partnerId()))),
          "SETTLEMENT_NOT_FOUND");
    switch (task.action()) {
      case APPROVE -> {
        require(row.status().equals("REQUESTED") && row.canSend(), "SETTLEMENT_STATE_CONFLICT");
        require(Instant.now().isBefore(row.submitBefore()), "SETTLEMENT_CUTOFF_CLOSED");
        save(
            row,
            "APPROVED",
            row.paid(),
            row.chargedFee(),
            row.reservedAmount(),
            row.providerId(),
            row.completedAt(),
            "PENDING",
            0,
            command);
      }
      case CANCEL -> {
        require(
            !settlements.everAttempted(task.settlementId())
                && row.owner() == null
                && Set.of("REQUESTED", "APPROVED", "REVIEW").contains(row.status()),
            "SETTLEMENT_CANNOT_CANCEL");
        release(row, row.reservedAmount(), command, 1);
        save(
            row,
            "CANCELED",
            row.paid(),
            row.chargedFee(),
            BigDecimal.ZERO,
            row.providerId(),
            null,
            "MATCH",
            0,
            command);
      }
      case RESUME -> {
        require(row.status().equals("REVIEW") && row.owner() == null, "SETTLEMENT_STATE_CONFLICT");
        // REVIEW는 미확정 자금입니다. 다시 지급 확정하지 않고 조회부터 재개합니다.
        save(
            row,
            "UNKNOWN",
            row.paid(),
            row.chargedFee(),
            row.reservedAmount(),
            row.providerId(),
            null,
            "PENDING",
            0,
            command);
        settlements.resetAttempts(task.settlementId());
      }
      case CHECK -> {
        require(
            terminal(row.status()) && !row.status().equals("CANCELED") && row.owner() == null,
            "SETTLEMENT_STATE_CONFLICT");
        save(
            row,
            row.status(),
            row.paid(),
            row.chargedFee(),
            row.reservedAmount(),
            row.providerId(),
            row.completedAt(),
            "PENDING",
            0,
            command);
        settlements.resetAttempts(task.settlementId());
      }
    }
    if (task.adminId() != null)
      settlements.audit(
          UUID.fromString(row.partnerId()),
          task.settlementId(),
          task.adminId(),
          task.action().name(),
          task.reason(),
          json.writeValueAsString(settlements.find(task.settlementId())));
    return task.settlementId();
  }

  private UUID claim(SettlementTask.Claim task, TradingRows.Command command) {
    var row = locked(task.settlementId());
    require(!settlements.activeLease(task.settlementId()), "SETTLEMENT_BUSY");
    require(!row.nextAt().isAfter(Instant.now()), "SETTLEMENT_NOT_DUE");
    require(
        Set.of("APPROVED", "UNKNOWN", "PARTIAL").contains(row.status())
            || (terminal(row.status())
                && !row.status().equals("CANCELED")
                && row.checkStatus().equals("PENDING")),
        "SETTLEMENT_NOT_DUE");
    if (row.owner() != null) settlements.finishAttempt(UUID.fromString(row.owner()), "UNKNOWN");
    if (row.attempts() >= 10
        || (!settlements.everAttempted(task.settlementId())
            && !terminal(row.status())
            && (!row.canSend() || !Instant.now().isBefore(row.submitBefore())))) {
      save(
          row,
          terminal(row.status()) ? row.status() : "REVIEW",
          row.paid(),
          row.chargedFee(),
          row.reservedAmount(),
          row.providerId(),
          row.completedAt(),
          "UNAVAILABLE",
          0,
          command);
      return task.settlementId();
    }
    settlements.claim(task.settlementId(), task.owner(), command.id());
    settlements.attempt(task.settlementId(), task.owner(), command.id());
    return task.settlementId();
  }

  private UUID report(SettlementTask.Report task, TradingRows.Command command) {
    var row = locked(task.settlementId());
    require(settlements.owned(task.settlementId(), task.owner()), "SETTLEMENT_STALE_OWNER");
    var reply = task.reply();
    String verdict;
    if (terminal(row.status())) {
      verdict = reconciliationVerdict(row, reply);
      boolean retryCheck = verdict.equals("UNAVAILABLE") && row.attempts() < 10;
      save(
          row,
          row.status(),
          row.paid(),
          row.chargedFee(),
          row.reservedAmount(),
          row.providerId(),
          row.completedAt(),
          retryCheck ? "PENDING" : verdict,
          retryCheck ? backoff(row) : 0,
          command);
    } else if ("UNKNOWN".equals(reply.status())) {
      verdict = "UNAVAILABLE";
      save(
          row,
          row.attempts() >= 10 ? "REVIEW" : "UNKNOWN",
          row.paid(),
          row.chargedFee(),
          row.reservedAmount(),
          row.providerId(),
          null,
          verdict,
          backoff(row),
          command);
    } else if (!consistent(row, reply)) {
      verdict = "MISMATCH";
      save(
          row,
          "REVIEW",
          row.paid(),
          row.chargedFee(),
          row.reservedAmount(),
          row.providerId(),
          null,
          verdict,
          0,
          command);
    } else {
      verdict = "MATCH";
      BigDecimal paid = decimal(reply.paid()), fee = decimal(reply.chargedFee());
      BigDecimal payment = paid.subtract(row.paid()), charge = fee.subtract(row.chargedFee());
      BigDecimal remaining = row.reservedAmount().subtract(payment).subtract(charge);
      require(
          identities.clearingAccount(UUID.fromString(row.clearingAccountId()))
              && trading.isFeeAccount(UUID.fromString(row.feeAccountId())),
          "SETTLEMENT_ACCOUNTS_REQUIRED");
      if (payment.signum() > 0 || charge.signum() > 0)
        ledger.post(
            command,
            1,
            "SETTLEMENT_PAY",
            null,
            null,
            List.of(
                entry(
                    UUID.fromString(row.accountId()),
                    row.asset(),
                    LedgerWriter.Bucket.RESERVED,
                    payment.add(charge).negate()),
                entry(
                    UUID.fromString(row.clearingAccountId()),
                    row.asset(),
                    LedgerWriter.Bucket.AVAILABLE,
                    payment),
                entry(
                    UUID.fromString(row.feeAccountId()),
                    row.asset(),
                    LedgerWriter.Bucket.AVAILABLE,
                    charge)));
      if (reply.status().equals("REJECTED")) {
        release(row, remaining, command, 2);
        remaining = BigDecimal.ZERO;
      }
      boolean done = terminal(reply.status());
      save(
          row,
          nextPaymentStatus(row, reply, paid),
          paid,
          fee,
          remaining,
          reply.providerId(),
          done ? Instant.parse(reply.completedAt()).truncatedTo(ChronoUnit.MICROS) : null,
          done ? "PENDING" : verdict,
          done ? 60 : backoff(row),
          command);
      if (done) settlements.resetAttempts(task.settlementId());
    }
    settlements.check(task.settlementId(), command.id(), verdict, json.writeValueAsString(reply));
    settlements.finishAttempt(task.owner(), "SAVED");
    return task.settlementId();
  }

  private String reconciliationVerdict(SettlementRow row, SettlementReply reply) {
    if ("UNKNOWN".equals(reply.status())) return "UNAVAILABLE";
    if (!consistent(row, reply)) return "MISMATCH";
    boolean samePayment =
        row.status().equals(reply.status())
            && decimal(reply.paid()).compareTo(row.paid()) == 0
            && decimal(reply.chargedFee()).compareTo(row.chargedFee()) == 0
            && Objects.equals(row.providerId(), reply.providerId());
    // consistent는 완료 상태의 시각도 검증합니다. 다른 상태는 여기서 중단합니다.
    if (!samePayment) return "MISMATCH";
    Instant completed = Instant.parse(reply.completedAt()).truncatedTo(ChronoUnit.MICROS);
    if (!Objects.equals(row.completedAt(), completed)) return "MISMATCH";
    return ledgerMatches(row) ? "MATCH" : "MISMATCH";
  }

  private String nextPaymentStatus(SettlementRow row, SettlementReply reply, BigDecimal paid) {
    if (terminal(reply.status())) return reply.status();
    if (row.attempts() >= 10) return "REVIEW";
    if (paid.signum() > 0) return "PARTIAL";
    return "UNKNOWN";
  }

  /** 정산 번호·자산·누적 지급액을 함께 확인합니다. 불일치하면 자금을 움직이지 않습니다. */
  private boolean consistent(SettlementRow row, SettlementReply r) {
    try {
      if (!row.id().equals(r.settlementId())
          || !row.asset().equals(r.asset())
          || !row.beneficiary().equals(r.beneficiary())
          || decimal(r.amount()).compareTo(row.amount()) != 0
          || decimal(r.fee()).compareTo(row.fee()) != 0
          || r.providerId() == null
          || !r.providerId().matches("[a-zA-Z0-9_-]{1,128}")
          || (row.providerId() != null && !row.providerId().equals(r.providerId()))) return false;
      var paid = decimal(r.paid());
      var fee = decimal(r.chargedFee());
      Integer scale = identities.assetScale(row.asset());
      if (scale == null
          || paid.scale() > scale
          || fee.scale() > scale
          || paid.compareTo(row.paid()) < 0
          || paid.compareTo(row.amount()) > 0
          || fee.compareTo(row.chargedFee()) < 0
          || fee.compareTo(row.fee()) > 0) return false;
      if (terminal(r.status())) {
        Instant at = Instant.parse(r.completedAt());
        if (at.isAfter(Instant.now().plusSeconds(300))
            || at.isBefore(row.businessDate().atStartOfDay(ZoneId.of(row.zoneId())).toInstant()))
          return false;
      }
      return switch (r.status()) {
        case "CONFIRMED" -> paid.compareTo(row.amount()) == 0 && fee.compareTo(row.fee()) == 0;
        case "REJECTED" -> paid.compareTo(row.amount()) < 0 && fee.signum() == 0;
        case "ACCEPTED", "PARTIAL" -> paid.compareTo(row.amount()) < 0 && fee.signum() == 0;
        default -> false;
      };
    } catch (RuntimeException invalid) {
      return false;
    }
  }

  private boolean ledgerMatches(SettlementRow row) {
    return settlements
                .paidLedger(UUID.fromString(row.id()), UUID.fromString(row.clearingAccountId()))
                .compareTo(row.paid())
            == 0
        && settlements
                .paidLedger(UUID.fromString(row.id()), UUID.fromString(row.feeAccountId()))
                .compareTo(row.chargedFee())
            == 0;
  }

  public static BigDecimal decimal(String text) {
    if (text == null || text.length() > 80 || !text.matches("[0-9]+(\\.[0-9]+)?"))
      throw new IllegalArgumentException("금액 문자열 오류");
    return new BigDecimal(text).stripTrailingZeros();
  }

  private void release(
      SettlementRow row, BigDecimal amount, TradingRows.Command command, int operation) {
    if (amount.signum() == 0) return;
    UUID account = UUID.fromString(row.accountId());
    ledger.post(
        command,
        operation,
        "SETTLEMENT_RELEASE",
        null,
        null,
        List.of(
            entry(account, row.asset(), LedgerWriter.Bucket.RESERVED, amount.negate()),
            entry(account, row.asset(), LedgerWriter.Bucket.AVAILABLE, amount)));
  }

  private void save(
      SettlementRow r,
      String state,
      BigDecimal paid,
      BigDecimal fee,
      BigDecimal reserved,
      String provider,
      Instant completed,
      String check,
      int delay,
      TradingRows.Command c) {
    settlements.update(
        UUID.fromString(r.id()),
        state,
        paid,
        fee,
        reserved,
        provider,
        completed,
        check,
        delay,
        c.id());
  }

  private void validateAccounts() {
    require(!clearingSetting.isBlank() && !feeSetting.isBlank(), "SETTLEMENT_ACCOUNTS_REQUIRED");
    require(
        identities.clearingAccount(UUID.fromString(clearingSetting))
            && trading.isFeeAccount(UUID.fromString(feeSetting)),
        "SETTLEMENT_ACCOUNTS_REQUIRED");
  }

  private SettlementRow locked(UUID id) {
    var row = settlements.lock(id);
    require(row != null, "SETTLEMENT_NOT_FOUND");
    return row;
  }

  private static boolean terminal(String status) {
    return Set.of("CONFIRMED", "REJECTED", "CANCELED").contains(status);
  }

  private static int backoff(SettlementRow row) {
    return Math.min(300, 5 << Math.min(row.attempts() - 1, 6));
  }

  private static void require(boolean valid, String code) {
    if (!valid) throw new OrderRequestException(code);
  }

  private static LedgerWriter.Entry entry(
      UUID account, String asset, LedgerWriter.Bucket bucket, BigDecimal amount) {
    return new LedgerWriter.Entry(account, asset, bucket, amount);
  }

  private static String digest(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
