package com.titanexchange.trading;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.TraceContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 엔진 소유권 검증 후, 기존 거래 트랜잭션 안에서만 실행합니다. 외부 HTTP는 호출하지 않습니다. */
@Component
public class DepositProcessor {
  private final TradingMapper trading;
  private final com.titanexchange.deposit.SimulatedDepositMapper source;
  private final DepositMapper deposits;
  private final LedgerWriter ledger;
  private final String clearingSetting;
  private final JsonMapper json = JsonSupport.mapper();

  public DepositProcessor(
      TradingMapper trading,
      com.titanexchange.deposit.SimulatedDepositMapper source,
      DepositMapper deposits,
      LedgerWriter ledger,
      @Value("${titan.transfers.clearing-account-id:}") String clearingSetting) {
    this.trading = trading;
    this.source = source;
    this.deposits = deposits;
    this.ledger = ledger;
    this.clearingSetting = clearingSetting;
  }

  private record Result(UUID id, String status, String code, boolean succeeded) {}

  CommittedOrder execute(
      TradingRequest request, TraceContext trace, Instant receivedAt, long sequence) {
    return execute(request, trace, receivedAt, sequence, "SIM");
  }

  private CommittedOrder execute(
      TradingRequest request,
      TraceContext trace,
      Instant receivedAt,
      long sequence,
      String network) {
    if (!deposits.systemActor(request.actorId()))
      throw new OrderRequestException("SYSTEM_ACTOR_REQUIRED");
    if (request instanceof CollectBitcoinDeposit bitcoin)
      return collectBitcoin(bitcoin, trace, receivedAt, sequence);
    if (request instanceof CollectSimulatedDeposit collection)
      return collect(collection, trace, receivedAt, sequence);
    String hash =
        digest(
            ("SIM".equals(network) ? "" : network + ":")
                + request.getClass().getSimpleName()
                + ":"
                + json.writeValueAsString(request));
    var saved = trading.findCommand(request.actorId(), request.requestId());
    if (saved != null) {
      if (!saved.payloadHash().equals(hash))
        throw new OrderRequestException("IDEMPOTENCY_KEY_CONFLICT");
      return new CommittedOrder(
          json.readValue(saved.responseBody(), OrderOutcome.class), null, null, sequence);
    }
    String type = request instanceof ObserveDeposit ? "OBSERVE_DEPOSIT" : "CREDIT_DEPOSIT";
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
    // FK가 참조할 명령을 먼저 저장하고 같은 트랜잭션에서 최종 결과로 마무리합니다.
    trading.insertCommand(command, "DEPOSIT_PROCESSING", true);
    Result result =
        request instanceof ObserveDeposit observation
            ? observe(observation, command, network)
            : credit((CreditDeposit) request, command);
    if (deposits.finishCommand(command.id(), result.code(), result.succeeded()) != 1) {
      throw new IllegalStateException("입금 명령 결과 저장 실패");
    }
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
            result.id());
    trading.insertResult(command.id(), json.writeValueAsString(outcome));
    if (trading.advanceEngine(command.sequence()) != 1)
      throw new IllegalStateException("엔진 순번 저장 실패");
    org.slf4j.LoggerFactory.getLogger(DepositProcessor.class)
        .info("DEPOSIT_RESULT_PREPARED deposit_id={} code={}", result.id(), result.code());
    return new CommittedOrder(outcome, null, null, command.sequence());
  }

  private Result observe(ObserveDeposit request, TradingRows.Command command, String network) {
    var row = deposits.findEvent(request.transactionHash(), request.eventIndex(), network);
    if (row != null) {
      boolean conflict =
          !row.asset().equals(request.asset())
              || !row.address().equals(request.address())
              || !row.memo().equals(request.memo())
              || row.amount().compareTo(request.amount()) != 0;
      if (row.status().equals("HELD") || row.status().equals("REVIEW_REQUIRED")) {
        return new Result(row.id(), row.status(), "DEPOSIT_REVIEW_PENDING", true);
      }
      boolean invalid =
          conflict
              || !request.valid()
              || (row.status().equals("CREDITED")
                  && request.confirmations() < row.requiredConfirmations());
      String status = row.status();
      String reason = null;
      if (invalid) {
        status = row.status().equals("CREDITED") ? "REVIEW_REQUIRED" : "HELD";
        reason = conflict ? "EVENT_CONFLICT" : "EVENT_INVALIDATED";
      }
      deposits.observe(row.id(), request.confirmations(), status, reason);
      if (!status.equals(row.status()))
        deposits.event(row.id(), command, row.status(), status, reason);
      return new Result(
          row.id(), status, invalid ? "DEPOSIT_REVIEW_REQUIRED" : "DEPOSIT_OBSERVED", true);
    }
    Integer scale = deposits.assetScale(request.asset());
    if (scale == null || Math.max(0, request.amount().scale()) > scale)
      return new Result(null, null, "INVALID_DEPOSIT_ASSET_OR_AMOUNT", false);
    var address = deposits.address(request, network);
    String reason = null;
    if (!request.valid()) {
      reason = "EVENT_INVALIDATED";
    } else if (address == null) {
      reason = "ADDRESS_OR_RULE_UNKNOWN";
    } else if (!address.enabled()) {
      reason = "DEPOSIT_DISABLED";
    }
    String status = reason == null ? "DETECTED" : "HELD";
    UUID id = UUID.randomUUID();
    deposits.insert(id, request, network, address, status, reason, command);
    deposits.event(id, command, null, status, reason == null ? "EVENT_DETECTED" : reason);
    return new Result(id, status, "DEPOSIT_OBSERVED", true);
  }

  private Result credit(CreditDeposit request, TradingRows.Command command) {
    var row = deposits.find(request.depositId());
    if (row == null) return new Result(request.depositId(), null, "DEPOSIT_NOT_FOUND", false);
    if (row.status().equals("CREDITED"))
      return new Result(row.id(), row.status(), "DEPOSIT_ALREADY_CREDITED", true);
    if (!row.status().equals("DETECTED"))
      return new Result(row.id(), row.status(), "DEPOSIT_HELD", false);
    if (row.confirmations() < row.requiredConfirmations())
      return new Result(row.id(), row.status(), "DEPOSIT_NOT_CONFIRMED", false);
    if (!deposits.creditEnabled(row.id()))
      return new Result(row.id(), row.status(), "DEPOSIT_DISABLED", false);
    if (clearingSetting.isBlank()) throw new IllegalStateException("입금 반대 계정 설정이 필요합니다.");
    UUID clearing = UUID.fromString(clearingSetting);
    if (!deposits.clearingAccount(clearing))
      throw new IllegalStateException("활성 EXTERNAL_CLEARING 계정이 필요합니다.");
    ledger.post(
        command,
        1,
        "DEPOSIT_CREDIT",
        null,
        null,
        List.of(
            new LedgerWriter.Entry(
                clearing, row.asset(), LedgerWriter.Bucket.AVAILABLE, row.amount().negate()),
            new LedgerWriter.Entry(
                row.accountId(), row.asset(), LedgerWriter.Bucket.AVAILABLE, row.amount())));
    if (deposits.credit(row.id(), command.id()) != 1)
      throw new IllegalStateException("입금 상태 변경 실패");
    deposits.event(row.id(), command, row.status(), "CREDITED", "CONFIRMATIONS_SATISFIED");
    return new Result(row.id(), "CREDITED", "DEPOSIT_CREDITED", true);
  }

  /** 모의 관찰·확정·수집 위치를 함께 커밋합니다. 외부 노드 HTTP를 이 안에 넣지 않습니다. */
  private CommittedOrder collect(
      CollectSimulatedDeposit request, TraceContext trace, Instant receivedAt, long sequence) {
    var row = source.lock(request.sourceId());
    if (row == null) throw new OrderRequestException("DEPOSIT_SOURCE_NOT_FOUND");
    var observed =
        execute(
            new ObserveDeposit(
                request.actorId(),
                request.requestId() + "-observe",
                row.asset(),
                row.transactionHash(),
                row.eventIndex(),
                row.address(),
                row.memo(),
                row.amount(),
                row.confirmations(),
                row.valid()),
            trace,
            receivedAt,
            sequence);
    var result = observed;
    if ("DETECTED".equals(observed.outcome().status())) {
      result =
          execute(
              new CreditDeposit(
                  request.actorId(),
                  request.requestId() + "-credit",
                  observed.outcome().depositId()),
              trace,
              receivedAt,
              observed.sequence());
    }
    // 계정·네트워크 중지로 반영하지 못했으면 5초 후 새 요청 키로 다시 검증합니다.
    // 확인 횟수 부족은 다음 관찰값 변경을 기다립니다.
    source.finish(row.id(), !"DEPOSIT_DISABLED".equals(result.outcome().code()));
    return result;
  }

  private CommittedOrder collectBitcoin(
      CollectBitcoinDeposit request, TraceContext trace, Instant receivedAt, long sequence) {
    var observed =
        execute(
            new ObserveDeposit(
                request.actorId(),
                request.requestId() + "-observe",
                "RBTC",
                request.transactionHash(),
                request.outputIndex(),
                request.address(),
                "",
                request.amount(),
                request.confirmations(),
                request.valid()),
            trace,
            receivedAt,
            sequence,
            "BITCOIN_REGTEST");
    if (!"DETECTED".equals(observed.outcome().status())) return observed;
    return execute(
        new CreditDeposit(
            request.actorId(), request.requestId() + "-credit", observed.outcome().depositId()),
        trace,
        receivedAt,
        observed.sequence(),
        "BITCOIN_REGTEST");
  }

  private String digest(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }
}
