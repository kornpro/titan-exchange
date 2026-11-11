package com.titanexchange.trading;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.compliance.ComplianceGate;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.ramp.*;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 고정 견적 교환의 금융 담당자. 외부 HTTP 없이 명령·원장·진행 상태를 함께 커밋합니다. */
@Component
public class RampProcessor {
  private final ComplianceGate compliance;
  private final TradingMapper trading;
  private final DepositMapper identities;
  private final RampMapper ramps;
  private final LedgerWriter ledger;
  private final String clearingSetting, feeSetting;
  private final int maxPending;
  private final JsonMapper json = JsonSupport.mapper();

  public RampProcessor(
      ComplianceGate compliance,
      TradingMapper trading,
      DepositMapper identities,
      RampMapper ramps,
      LedgerWriter ledger,
      @Value("${titan.transfers.clearing-account-id:}") String clearing,
      @Value("${titan.trading.fee-account-id:}") String fee,
      @Value("${titan.ramp.max-pending-per-partner:1000}") int limit) {
    this.compliance = compliance;
    if (limit < 1 || limit > 10000) throw new IllegalArgumentException("Ramp 대기 한도는 1~10000입니다.");
    this.trading = trading;
    this.identities = identities;
    this.ramps = ramps;
    this.ledger = ledger;
    clearingSetting = clearing;
    feeSetting = fee;
    maxPending = limit;
  }

  CommittedOrder execute(RampTask task, TraceContext trace, Instant received, long sequence) {
    authorize(task);
    String type =
        switch (task) {
          case RampTask.Quote ignored -> "RAMP_QUOTE";
          case RampTask.Claim ignored -> "RAMP_CLAIM";
          case RampTask.Report ignored -> "RAMP_REPORT";
          case RampTask.Decision d -> "RAMP_" + d.action().name();
        };
    String hash = digest(type + ":" + json.writeValueAsString(task));
    var old = trading.findCommand(task.actorId(), task.requestId());
    if (old != null) {
      require(old.payloadHash().equals(hash), "IDEMPOTENCY_KEY_CONFLICT");
      return new CommittedOrder(
          json.readValue(old.responseBody(), OrderOutcome.class), null, null, sequence);
    }
    var c =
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
    org.slf4j.MDC.put("transaction.id", c.id().toString());
    org.slf4j.MDC.put("command.sequence", Long.toString(c.sequence()));
    trading.insertCommand(c, "RAMP_RECORDED", true);
    UUID id =
        switch (task) {
          case RampTask.Quote q -> quote(q, c);
          case RampTask.Decision d -> decide(d, c);
          case RampTask.Claim x -> claim(x, c);
          case RampTask.Report x -> report(x, c);
        };
    var row = ramps.find(id);
    var outcome =
        new OrderOutcome(
            c.id(),
            "RAMP_" + row.status(),
            null,
            row.status(),
            null,
            null,
            null,
            c.rootUuid(),
            c.executionUuid(),
            null,
            null,
            null,
            null,
            id);
    identities.finishCommand(c.id(), outcome.code(), true);
    trading.insertResult(c.id(), json.writeValueAsString(outcome));
    require(trading.advanceEngine(c.sequence()) == 1, "RAMP_SEQUENCE_ERROR");
    org.slf4j.LoggerFactory.getLogger(getClass())
        .info("RAMP_RECORDED ramp_id={} phase={} status={}", id, row.phase(), row.status());
    return new CommittedOrder(outcome, null, null, c.sequence());
  }

  private void authorize(RampTask task) {
    if (task instanceof RampTask.Claim
        || task instanceof RampTask.Report
        || (task instanceof RampTask.Decision d && d.action() == RampTask.Action.TRADE)) {
      require(identities.systemActor(task.actorId()), "SYSTEM_ACTOR_REQUIRED");
      return;
    }
    if (task instanceof RampTask.Decision d && d.adminId() != null) {
      require(ramps.authorized(d.adminId(), task.actorId()), "RAMP_PERMISSION_REQUIRED");
      return;
    }
    var customer = trading.findCustomer(task.actorId());
    require(customer != null && customer.status().equals("ACTIVE"), "CUSTOMER_NOT_ACTIVE");
    if (task instanceof RampTask.Decision d)
      require(
          Set.of(RampTask.Action.ACCEPT, RampTask.Action.CANCEL).contains(d.action()),
          "RAMP_PERMISSION_REQUIRED");
  }

  private UUID quote(RampTask.Quote q, TradingRows.Command c) {
    compliance.identity(q.actorId(), q.requestId(), c.payloadHash());
    var p = ramps.profile(q.actorId(), q.marketId());
    require(p != null, "RAMP_PROFILE_DISABLED");
    require(ramps.pending(p.partnerId(), maxPending) < maxPending, "RAMP_BACKLOG_FULL");
    require(
        !p.accountId().equals(p.liquidityAccountId()) && ramps.liquidity(p.liquidityAccountId()),
        "RAMP_LIQUIDITY_ACCOUNT_REQUIRED");
    boolean on = q.direction().equals("ON");
    int inputScale = on ? p.quoteScale() : p.baseScale();
    require(q.amount().scale() <= inputScale, "INVALID_RAMP_AMOUNT");
    BigDecimal quoteValue =
        on
            ? q.amount()
            : q.amount().multiply(p.price()).setScale(p.quoteScale(), RoundingMode.DOWN);
    require(
        quoteValue.compareTo(p.minimumQuote()) >= 0
            && quoteValue.compareTo(p.maximumQuote()) <= 0
            && quoteValue.compareTo(p.fee()) > 0,
        "INVALID_RAMP_AMOUNT");
    BigDecimal output = quoteValue.subtract(p.fee());
    if (on) output = output.divide(p.price(), p.baseScale(), RoundingMode.DOWN);
    require(
        output.signum() > 0 && output.precision() - output.scale() <= 20, "INVALID_RAMP_AMOUNT");
    BigDecimal stock = on ? output : output.add(p.fee());
    require(!clearingSetting.isBlank() && !feeSetting.isBlank(), "RAMP_ACCOUNTS_REQUIRED");
    UUID clearing = UUID.fromString(clearingSetting), fee = UUID.fromString(feeSetting);
    require(
        identities.clearingAccount(clearing) && trading.isFeeAccount(fee),
        "RAMP_ACCOUNTS_REQUIRED");
    UUID id = UUID.randomUUID();
    ramps.insert(
        id,
        p,
        q.marketId(),
        clearing,
        fee,
        q.direction(),
        on ? p.quoteAsset() : p.baseAsset(),
        on ? p.baseAsset() : p.quoteAsset(),
        q.amount(),
        output,
        stock,
        c.recordedAt().plusSeconds(p.quoteSeconds()),
        c);
    return id;
  }

  private UUID decide(RampTask.Decision d, TradingRows.Command c) {
    var r = locked(d.rampId());
    var s = new RampState(r);
    if (d.adminId() == null && d.action() != RampTask.Action.TRADE)
      require(d.actorId().toString().equals(ramps.actor(r.partnerId())), "RAMP_NOT_FOUND");
    switch (d.action()) {
      case ACCEPT -> {
        require(r.status().equals("QUOTED"), "RAMP_STATE_CONFLICT");
        if (!c.recordedAt().isBefore(r.expiresAt())) {
          s.status = "EXPIRED";
          break;
        }
        require(ramps.allowed(r.partnerId(), r.marketId()), "RAMP_PROFILE_DISABLED");
        require(ramps.liquidity(r.liquidityAccountId()), "RAMP_LIQUIDITY_ACCOUNT_REQUIRED");
        compliance.require(
            d.actorId(),
            "RAMP",
            d.requestId(),
            ComplianceGate.digest(json.writeValueAsString(List.of(d, r))),
            r.inputAsset(),
            r.inputAmount());
        var available = trading.available(r.liquidityAccountId(), r.outputAsset());
        require(
            available != null && available.compareTo(r.liquidityAmount()) >= 0,
            "RAMP_INSUFFICIENT_LIQUIDITY");
        move(
            c,
            1,
            "RAMP_RESERVE",
            r.outputAsset(),
            r.liquidityAccountId(),
            LedgerWriter.Bucket.AVAILABLE,
            r.liquidityAccountId(),
            LedgerWriter.Bucket.RESERVED,
            r.liquidityAmount());
        s.liquidityReserved = r.liquidityAmount();
        s.status = "FUNDING";
        s.fundingDueAt = c.recordedAt().plusSeconds(r.fundingSeconds());
      }
      case CANCEL -> {
        require(
            Set.of("QUOTED", "FUNDING").contains(r.status())
                && !ramps.attempted(r.id())
                && r.owner() == null,
            "RAMP_CANNOT_CANCEL");
        releaseLiquidity(r, s, c, 1);
        s.status = "CANCELED";
      }
      case TRADE -> {
        require(r.status().equals("READY_TRADE"), "RAMP_STATE_CONFLICT");
        trade(r, s, c);
      }
      case RESUME -> {
        require(r.status().equals("REVIEW") && r.owner() == null, "RAMP_STATE_CONFLICT");
        s.status = r.phase();
        if (r.phase().equals("FUNDING") && r.funded().signum() > 0) s.status = "READY_TRADE";
        s.attempts = 0;
        s.checkStatus = "NONE";
      }
      case CHECK -> {
        require(r.terminal() && r.owner() == null, "RAMP_STATE_CONFLICT");
        s.checkStatus = "PENDING";
        s.attempts = 0;
      }
      case REFUND -> {
        require(
            !r.traded()
                && r.inputReserved().signum() > 0
                && r.owner() == null
                && Set.of("READY_TRADE", "REVIEW").contains(r.status()),
            "RAMP_CANNOT_REFUND");
        startRefund(r, s, c, 1);
      }
    }
    save(r, s, c, 0);
    if (d.adminId() != null)
      ramps.audit(
          d.adminId(),
          r.partnerId(),
          r.id(),
          d.action().name(),
          d.reason(),
          json.writeValueAsString(s));
    return r.id();
  }

  private void trade(RampRow r, RampState s, TradingRows.Command c) {
    // 입금 완료 후 계약이 중지되면 교환하지 않고 원래 입금처에 반환합니다.
    if (!ramps.allowed(r.partnerId(), r.marketId())
        || !ramps.liquidity(r.liquidityAccountId())
        || !trading.isFeeAccount(r.feeAccountId())) {
      startRefund(r, s, c, 1);
      return;
    }
    require(!r.traded() && r.funded().compareTo(r.inputAmount()) == 0, "RAMP_FUNDING_REQUIRED");
    boolean on = r.direction().equals("ON");
    var entries = new ArrayList<LedgerWriter.Entry>();
    entries.add(
        entry(
            r.accountId(), r.inputAsset(), LedgerWriter.Bucket.RESERVED, r.inputAmount().negate()));
    entries.add(
        entry(
            r.liquidityAccountId(),
            r.inputAsset(),
            LedgerWriter.Bucket.AVAILABLE,
            on ? r.inputAmount().subtract(r.fee()) : r.inputAmount()));
    entries.add(
        entry(
            r.liquidityAccountId(),
            r.outputAsset(),
            LedgerWriter.Bucket.RESERVED,
            r.liquidityAmount().negate()));
    entries.add(
        entry(r.accountId(), r.outputAsset(), LedgerWriter.Bucket.RESERVED, r.outputAmount()));
    entries.add(entry(r.feeAccountId(), r.feeAsset(), LedgerWriter.Bucket.AVAILABLE, r.fee()));
    ledger.post(c, 1, "RAMP_TRADE", null, null, entries);
    s.inputReserved = BigDecimal.ZERO;
    s.liquidityReserved = BigDecimal.ZERO;
    s.outputReserved = r.outputAmount();
    s.traded = true;
    s.phase = "PAYOUT";
    s.status = "PAYOUT";
    s.attempts = 0;
    ramps.check(
        r.id(),
        c.id(),
        "TRADE",
        "MATCH",
        json.writeValueAsString(
            Map.of(
                "price",
                r.price(),
                "input",
                r.inputAmount(),
                "output",
                r.outputAmount(),
                "fee",
                r.fee())));
  }

  private UUID claim(RampTask.Claim task, TradingRows.Command c) {
    var r = locked(task.rampId());
    require(!ramps.activeLease(r.id()), "RAMP_BUSY");
    require(!r.nextAt().isAfter(Instant.now()), "RAMP_NOT_DUE");
    require(
        Set.of("FUNDING", "PAYOUT", "REFUND").contains(r.status())
            || (r.terminal() && r.checkStatus().equals("PENDING")),
        "RAMP_NOT_DUE");
    if (r.owner() != null) ramps.finish(r.owner(), "UNKNOWN");
    if (r.attempts() >= 10) {
      var s = new RampState(r);
      if (!r.terminal()) s.status = "REVIEW";
      s.checkStatus = "UNAVAILABLE";
      save(r, s, c, 0);
      return r.id();
    }
    ramps.claim(r.id(), task.owner(), c.id());
    ramps.attempt(r.id(), r.phase(), task.owner(), c.id());
    return r.id();
  }

  private UUID report(RampTask.Report task, TradingRows.Command c) {
    var r = locked(task.rampId());
    require(ramps.owned(r.id(), task.owner()), "RAMP_STALE_OWNER");
    var s = new RampState(r);
    var reply = task.reply();
    String verdict = "MATCH";
    int delay = 0;
    if (r.terminal()) {
      verdict = reconcile(r, reply, task.funding());
      s.checkStatus = verdict;
      if (verdict.equals("UNAVAILABLE") && r.attempts() < 10) {
        s.checkStatus = "PENDING";
        delay = backoff(r);
      }
    } else if ("UNKNOWN".equals(reply.status())) {
      verdict = "UNAVAILABLE";
      s.checkStatus = verdict;
      delay = backoff(r);
      if (r.attempts() >= 10) s.status = "REVIEW";
    } else if (!consistent(r, reply, r.phase())) {
      verdict = "MISMATCH";
      s.status = "REVIEW";
      s.checkStatus = verdict;
    } else if (r.phase().equals("FUNDING")) {
      if (reply.status().equals("PENDING")) {
        delay = backoff(r);
        if (r.attempts() >= 10) s.status = "REVIEW";
      } else funding(r, s, reply, c);
    } else {
      payout(r, s, reply, c);
      if (Set.of("COMPLETED", "REFUNDED", "PAYOUT_REJECTED").contains(s.status)) {
        s.checkStatus = "PENDING";
        s.attempts = 0;
        delay = 60;
      } else {
        delay = backoff(r);
        if (r.attempts() >= 10) s.status = "REVIEW";
      }
    }
    save(r, s, c, delay);
    ramps.check(r.id(), c.id(), r.phase(), verdict, json.writeValueAsString(task));
    ramps.finish(task.owner(), "SAVED");
    return r.id();
  }

  private void funding(RampRow r, RampState s, RampReply reply, TradingRows.Command c) {
    BigDecimal received = decimal(reply.settled());
    s.fundingProvider = reply.providerId();
    s.fundedAt = timestamp(reply.completedAt());
    if (received.signum() == 0) {
      releaseLiquidity(r, s, c, 1);
      s.status = "EXPIRED";
      s.checkStatus = "MATCH";
      return;
    }
    require(r.funded().signum() == 0, "RAMP_FUNDING_ALREADY_RECORDED");
    move(
        c,
        1,
        "RAMP_FUND",
        r.inputAsset(),
        r.clearingAccountId(),
        LedgerWriter.Bucket.AVAILABLE,
        r.accountId(),
        LedgerWriter.Bucket.RESERVED,
        received);
    s.funded = received;
    s.inputReserved = received;
    s.attempts = 0;
    if (received.compareTo(r.inputAmount()) != 0
        || s.fundedAt.isAfter(r.fundingDueAt())
        || !ramps.allowed(r.partnerId(), r.marketId())) {
      startRefund(r, s, c, 2);
      return;
    }
    s.status = "READY_TRADE";
  }

  private void payout(RampRow r, RampState s, RampReply reply, TradingRows.Command c) {
    boolean refund = r.phase().equals("REFUND");
    BigDecimal prior = refund ? r.refunded() : r.paid();
    BigDecimal total = decimal(reply.settled());
    BigDecimal delta = total.subtract(prior);
    String asset = refund ? r.inputAsset() : r.outputAsset();
    if (delta.signum() > 0)
      move(
          c,
          1,
          refund ? "RAMP_REFUND" : "RAMP_PAY",
          asset,
          r.accountId(),
          LedgerWriter.Bucket.RESERVED,
          r.clearingAccountId(),
          LedgerWriter.Bucket.AVAILABLE,
          delta);
    s.transferProvider = reply.providerId();
    if (refund) {
      s.refunded = total;
      s.inputReserved = r.inputReserved().subtract(delta);
    } else {
      s.paid = total;
      s.outputReserved = r.outputReserved().subtract(delta);
    }
    if (reply.status().equals("CONFIRMED")) {
      s.status = refund ? "REFUNDED" : "COMPLETED";
      s.completedAt = timestamp(reply.completedAt());
    } else if (reply.status().equals("REJECTED")) {
      if (refund) {
        s.status = "REVIEW";
        return;
      }
      // 교환은 이미 확정됐습니다. 지급 거절은 교환 취소가 아니며 남은 출력 자산만 사용 가능하게 돌립니다.
      move(
          c,
          2,
          "RAMP_RELEASE",
          r.outputAsset(),
          r.accountId(),
          LedgerWriter.Bucket.RESERVED,
          r.accountId(),
          LedgerWriter.Bucket.AVAILABLE,
          s.outputReserved);
      s.outputReserved = BigDecimal.ZERO;
      s.status = "PAYOUT_REJECTED";
      s.completedAt = timestamp(reply.completedAt());
    }
  }

  private void startRefund(RampRow r, RampState s, TradingRows.Command c, int operation) {
    releaseLiquidity(r, s, c, operation);
    s.phase = "REFUND";
    s.status = "REFUND";
    s.attempts = 0;
    s.checkStatus = "NONE";
  }

  private void releaseLiquidity(RampRow r, RampState s, TradingRows.Command c, int operation) {
    move(
        c,
        operation,
        "RAMP_RELEASE",
        r.outputAsset(),
        r.liquidityAccountId(),
        LedgerWriter.Bucket.RESERVED,
        r.liquidityAccountId(),
        LedgerWriter.Bucket.AVAILABLE,
        s.liquidityReserved);
    s.liquidityReserved = BigDecimal.ZERO;
  }

  private boolean consistent(RampRow r, RampReply x, String phase) {
    try {
      if (x == null || !r.id().toString().equals(x.rampId()) || !phase.equals(x.phase()))
        return false;
      boolean funding = phase.equals("FUNDING"), refund = phase.equals("REFUND");
      String asset = funding || refund ? r.inputAsset() : r.outputAsset();
      String beneficiary = funding || refund ? r.source() : r.beneficiary();
      BigDecimal amount = funding ? r.inputAmount() : refund ? r.funded() : r.outputAmount();
      if (!asset.equals(x.asset())
          || !beneficiary.equals(x.beneficiary())
          || decimal(x.amount()).compareTo(amount) != 0) return false;
      if (x.providerId() == null || !x.providerId().matches("[A-Za-z0-9_-]{1,128}")) return false;
      String provider = funding ? r.fundingProvider() : r.transferProvider();
      if (provider != null && !provider.equals(x.providerId())) return false;
      BigDecimal total = decimal(x.settled());
      Integer scale = identities.assetScale(asset);
      BigDecimal prior = funding ? r.funded() : refund ? r.refunded() : r.paid();
      if (scale == null
          || total.scale() > scale
          || total.compareTo(prior) < 0
          || total.compareTo(amount) > 0) return false;
      if (Set.of("CONFIRMED", "REJECTED", "EXPIRED").contains(x.status())) {
        Instant at = timestamp(x.completedAt());
        if (at.isBefore(r.createdAt()) || at.isAfter(Instant.now().plusSeconds(300))) return false;
      }
      if (funding)
        return switch (x.status()) {
          case "PENDING" -> total.signum() == 0;
          case "CONFIRMED" -> total.signum() > 0;
          case "EXPIRED", "REJECTED" -> total.signum() == 0;
          default -> false;
        };
      return switch (x.status()) {
        case "CONFIRMED" -> total.compareTo(amount) == 0;
        case "PARTIAL", "PENDING", "REJECTED" -> total.compareTo(amount) < 0;
        default -> false;
      };
    } catch (RuntimeException invalid) {
      return false;
    }
  }

  private String reconcile(RampRow r, RampReply transfer, RampReply funding) {
    if (transfer == null
        || funding == null
        || "UNKNOWN".equals(transfer.status())
        || "UNKNOWN".equals(funding.status())) return "UNAVAILABLE";
    if (!consistent(r, funding, "FUNDING") || !consistent(r, transfer, r.phase()))
      return "MISMATCH";
    if (!"CONFIRMED".equals(funding.status())
        || decimal(funding.settled()).compareTo(r.funded()) != 0
        || !Objects.equals(timestamp(funding.completedAt()), r.fundedAt())) return "MISMATCH";
    String expected = r.status().equals("PAYOUT_REJECTED") ? "REJECTED" : "CONFIRMED";
    BigDecimal total = r.phase().equals("REFUND") ? r.refunded() : r.paid();
    if (!expected.equals(transfer.status())
        || decimal(transfer.settled()).compareTo(total) != 0
        || !Objects.equals(timestamp(transfer.completedAt()), r.completedAt())) return "MISMATCH";
    if (ramps.ledgerTotal(r.id(), "RAMP_FUND", r.accountId(), r.inputAsset()).compareTo(r.funded())
        != 0) return "MISMATCH";
    if (ramps
            .ledgerTotal(r.id(), "RAMP_PAY", r.clearingAccountId(), r.outputAsset())
            .compareTo(r.paid())
        != 0) return "MISMATCH";
    if (ramps
            .ledgerTotal(r.id(), "RAMP_REFUND", r.clearingAccountId(), r.inputAsset())
            .compareTo(r.refunded())
        != 0) return "MISMATCH";
    BigDecimal fee = r.traded() ? r.fee() : BigDecimal.ZERO;
    if (ramps.ledgerTotal(r.id(), "RAMP_TRADE", r.feeAccountId(), r.feeAsset()).compareTo(fee) != 0)
      return "MISMATCH";
    return "MATCH";
  }

  private void save(RampRow r, RampState s, TradingRows.Command c, int delay) {
    ramps.update(r.id(), s, delay, c.id());
  }

  private RampRow locked(UUID id) {
    var r = ramps.lock(id);
    require(r != null, "RAMP_NOT_FOUND");
    return r;
  }

  private void move(
      TradingRows.Command c,
      int index,
      String type,
      String asset,
      UUID from,
      LedgerWriter.Bucket fromBucket,
      UUID to,
      LedgerWriter.Bucket toBucket,
      BigDecimal amount) {
    if (amount.signum() == 0) return;
    ledger.post(
        c,
        index,
        type,
        null,
        null,
        List.of(
            entry(from, asset, fromBucket, amount.negate()), entry(to, asset, toBucket, amount)));
  }

  private static LedgerWriter.Entry entry(
      UUID a, String asset, LedgerWriter.Bucket b, BigDecimal amount) {
    return new LedgerWriter.Entry(a, asset, b, amount);
  }

  private static BigDecimal decimal(String x) {
    return SettlementProcessor.decimal(x);
  }

  private static Instant timestamp(String x) {
    return Instant.parse(x).truncatedTo(ChronoUnit.MICROS);
  }

  private static int backoff(RampRow r) {
    return Math.min(300, 5 << Math.min(Math.max(0, r.attempts() - 1), 6));
  }

  private static void require(boolean ok, String code) {
    if (!ok) throw new OrderRequestException(code);
  }

  private static String digest(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
