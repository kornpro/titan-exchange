package com.titanexchange.trading;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.compliance.ComplianceGate;
import com.titanexchange.logging.*;
import com.titanexchange.matching.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 거래 큐에서 호출하는 주문 트랜잭션입니다. */
@Service
public class OrderTransactionService {
  private final ComplianceGate compliance;
  private static final Logger log = LoggerFactory.getLogger(OrderTransactionService.class);
  private final com.titanexchange.admin.AdminAuditService audit;
  private final TradingMapper mapper;
  private final DepositProcessor deposits;
  private final WithdrawalProcessor withdrawals;
  private final SettlementProcessor settlements;
  private final RampProcessor ramps;
  private final com.titanexchange.admin.AdminMarketMapper marketAdmin;
  private final LedgerWriter ledger;
  private final TransactionTemplate transaction;
  private final JsonMapper json = JsonSupport.mapper();
  private final MatchingEngine matching = new MatchingEngine();
  private final TradingMetrics metrics;
  private final boolean kafkaEnabled;
  private final com.titanexchange.kafka.KafkaBacklog kafkaBacklog;
  private final String feeAccountSetting;
  private final com.titanexchange.replay.OrderReplayService replay;
  private final boolean initializeReplaySnapshot;
  private final com.titanexchange.replay.BalanceDecisionService balanceDecision;
  private final com.titanexchange.replay.MatchingReplayService matchingReplay;

  public OrderTransactionService(
      ComplianceGate compliance,
      TradingMapper mapper,
      DepositProcessor deposits,
      WithdrawalProcessor withdrawals,
      SettlementProcessor settlements,
      RampProcessor ramps,
      com.titanexchange.admin.AdminMarketMapper marketAdmin,
      com.titanexchange.admin.AdminAuditService audit,
      LedgerWriter ledger,
      PlatformTransactionManager transactionManager,
      @Value("${titan.trading.fee-account-id:}") String feeAccountSetting,
      TradingMetrics metrics,
      com.titanexchange.kafka.KafkaBacklog kafkaBacklog,
      @Value("${titan.kafka.enabled:false}") boolean kafkaEnabled,
      com.titanexchange.replay.OrderReplayService replay,
      @Value("${titan.trading.initialize-replay-snapshot:false}") boolean initializeReplaySnapshot,
      com.titanexchange.replay.MatchingReplayService matchingReplay,
      com.titanexchange.replay.BalanceDecisionService balanceDecision) {
    this.compliance = compliance;
    this.balanceDecision = balanceDecision;
    this.matchingReplay = matchingReplay;
    this.replay = replay;
    this.initializeReplaySnapshot = initializeReplaySnapshot;
    this.kafkaEnabled = kafkaEnabled;
    this.kafkaBacklog = kafkaBacklog;
    this.metrics = metrics;
    this.mapper = mapper;
    this.deposits = deposits;
    this.withdrawals = withdrawals;
    this.settlements = settlements;
    this.ramps = ramps;
    this.marketAdmin = marketAdmin;
    this.audit = audit;
    this.ledger = ledger;
    this.feeAccountSetting = feeAccountSetting;
    transaction = new TransactionTemplate(transactionManager);
    // 메서드 반환 시점에는 실제 커밋이 끝나야 합니다. 외부 HTTP 트랜잭션에 합류하지 않습니다.
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    transaction.setTimeout(15);
  }

  public OrderOutcome place(PlaceOrder request) {
    TraceContext parent = MdcScope.current();
    TraceContext execution = parent == null ? TraceContext.root() : parent.child();
    if (parent != null) log.info("ORDER_TASK_CREATED child_uuid={}", execution.uuid());
    try (MdcScope ignored = MdcScope.open(execution)) {
      log.info("ORDER_TRANSACTION_STARTED");
      Instant receivedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
      OrderOutcome outcome;
      try {
        outcome =
            transaction
                .execute(status -> execute(request, execution, receivedAt, null, null, -1))
                .outcome();
      } catch (RuntimeException error) {
        // 연결 장애는 커밋 결과가 불명확할 수 있습니다. 성공이나 롤백으로 단정하지 않습니다.
        log.error("ORDER_TRANSACTION_FAILED type={}", error.getClass().getSimpleName());
        throw error;
      }
      // 이 위치는 커밋 성공 후입니다. 재요청이면 이미 저장된 결과를 반환합니다.
      log.info("ORDER_RESULT_AVAILABLE command_id={} code={}", outcome.commandId(), outcome.code());
      return outcome;
    }
  }

  record RecoveredBooks(Map<UUID, IndexedOrderBook> books, long sequence) {}

  RecoveredBooks recover(EngineToken token) {
    return transaction.execute(
        status -> {
          TradingRows.EngineState state = mapper.lockEngine();
          verifyOwnership(state, token);
          configuredFeeAccount();
          if (initializeReplaySnapshot) replay.initialize();
          if (mapper.hasReservationMismatch())
            throw new IllegalStateException("잔고 예약 합계와 주문·출금 예약 합계가 다릅니다.");
          Map<UUID, IndexedOrderBook> books = new HashMap<>();
          for (String marketKey : mapper.findMarketIds()) {
            UUID marketId = UUID.fromString(marketKey);
            TradingRows.Market market = mapper.findMarket(marketId);
            MarketRules rules = market.rules();
            IndexedOrderBook book = new IndexedOrderBook(rules);
            for (TradingRows.ActiveOrder row : mapper.findActiveOrders(marketId)) {
              verifyReservation(row, market, rules);
              if (row.prioritySequence() > state.sequence())
                throw new IllegalStateException("복구 주문 순번이 엔진 순번보다 큽니다.");
              book.restore(row.order());
            }
            book.verifyUncrossed();
            books.put(marketId, book);
          }
          return new RecoveredBooks(books, state.sequence());
        });
  }

  CommittedOrder placeOnEngine(
      PlaceOrder request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      Map<UUID, IndexedOrderBook> books,
      long expectedSequence) {
    return transaction.execute(
        status -> execute(request, trace, receivedAt, token, books, expectedSequence));
  }

  CommittedOrder depositOnEngine(
      TradingRequest request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      long expectedSequence) {
    return transaction.execute(
        status -> {
          TradingRows.EngineState state = mapper.lockEngine();
          verifyOwnership(state, token);
          if (state.sequence() != expectedSequence)
            throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
          return deposits.execute(request, trace, receivedAt, state.sequence());
        });
  }

  CommittedOrder withdrawalOnEngine(
      TradingRequest request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      long expectedSequence) {
    return transaction.execute(
        status -> {
          var state = mapper.lockEngine();
          verifyOwnership(state, token);
          if (state.sequence() != expectedSequence)
            throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
          return withdrawals.execute(request, trace, receivedAt, state.sequence());
        });
  }

  CommittedOrder rampOnEngine(
      RampTask request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      long expectedSequence) {
    return transaction.execute(
        status -> {
          var state = mapper.lockEngine();
          verifyOwnership(state, token);
          if (state.sequence() != expectedSequence)
            throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
          return ramps.execute(request, trace, receivedAt, state.sequence());
        });
  }

  CommittedOrder settlementOnEngine(
      SettlementTask request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      long expectedSequence) {
    return transaction.execute(
        status -> {
          var state = mapper.lockEngine();
          verifyOwnership(state, token);
          if (state.sequence() != expectedSequence)
            throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
          return settlements.execute(request, trace, receivedAt, state.sequence());
        });
  }

  CommittedOrder cancelOnEngine(
      CancelOrder request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      Map<UUID, IndexedOrderBook> books,
      long expectedSequence) {
    return transaction.execute(
        status -> cancel(request, null, trace, receivedAt, token, books, expectedSequence));
  }

  CommittedOrder adminCancelOnEngine(
      AdminCancelOrder request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      Map<UUID, IndexedOrderBook> books,
      long expectedSequence) {
    return transaction.execute(
        status ->
            cancel(
                new CancelOrder(request.actorId(), request.requestId(), request.orderId()),
                request,
                trace,
                receivedAt,
                token,
                books,
                expectedSequence));
  }

  void auditAdminFailure(TradingRequest request, TraceContext trace, String code, boolean unknown) {
    if (request instanceof AdminWithdrawalDecision decision)
      withdrawals.failed(decision, trace, code, unknown);
    if (request instanceof AdminCancelOrder admin) audit.failed(admin, trace, code, unknown);
    if (request instanceof AdminMarketChange market)
      audit.marketFailed(market, trace, code, unknown);
  }

  private CommittedOrder cancel(
      CancelOrder request,
      AdminCancelOrder admin,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      Map<UUID, IndexedOrderBook> books,
      long expectedSequence) {
    // 1. 신규 주문과 같은 소유권·순번·중복 키 규칙을 적용합니다.
    TradingRows.EngineState state = mapper.lockEngine();
    verifyOwnership(state, token);
    if (state.sequence() != expectedSequence)
      throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
    UUID accountId;
    if (admin == null) {
      TradingRows.Customer customer = mapper.findCustomer(request.actorId());
      if (customer == null) throw new OrderRequestException("활성 고객 인증 주체가 아닙니다.");
      accountId = customer.id();
    } else {
      // HTTP 검사 후 큐에서 기다리는 동안 권한이 바뀔 수 있어 실행 시 다시 확인합니다.
      if (!audit.canCancel(admin)) throw new OrderRequestException("ADMIN_CANCEL_FORBIDDEN");
      String account = audit.orderAccount(request.orderId());
      accountId = account == null ? null : UUID.fromString(account);
    }
    String payloadHash =
        admin == null
            ? digest("CANCEL_ORDER|v1|" + request.orderId())
            : digest("ADMIN_CANCEL_ORDER|v1|" + request.orderId() + "|" + admin.reason());
    TradingRows.SavedCommand saved = mapper.findCommand(request.actorId(), request.requestId());
    if (saved != null) {
      if (!saved.payloadHash().equals(payloadHash))
        throw new OrderRequestException("IDEMPOTENCY_KEY_CONFLICT");
      log.info("ORDER_REPLAYED");
      return new CommittedOrder(
          json.readValue(saved.responseBody(), OrderOutcome.class), null, null, state.sequence());
    }
    TradingRows.Command command =
        new TradingRows.Command(
            UUID.randomUUID(),
            request.actorId(),
            request.requestId(),
            payloadHash,
            Math.addExact(state.sequence(), 1),
            UUID.fromString(trace.rootUuid()),
            UUID.fromString(trace.uuid()),
            trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
            receivedAt,
            Instant.now().truncatedTo(ChronoUnit.MICROS),
            "CANCEL_ORDER");
    org.slf4j.MDC.put("transaction.id", command.id().toString());
    org.slf4j.MDC.put("command.sequence", Long.toString(command.sequence()));

    // 2. 고객은 본인 계정으로 제한하고, 관리자는 권한 확인 후 대상 계정의 주문을 잠급니다.
    TradingRows.CancelTarget target = mapper.findCancelTarget(request.orderId(), accountId);
    String before = admin == null ? null : audit.snapshot(request.orderId());
    if (target == null) {
      var rejected = reject(command, "ORDER_NOT_FOUND");
      if (admin != null) audit.committed(admin, command, before, "ORDER_NOT_FOUND", false);
      return rejected;
    }
    boolean active = target.status().equals("OPEN") || target.status().equals("PARTIALLY_FILLED");
    LimitOrder memory = null;
    BigDecimal canceled = target.canceledQuantity();
    String resultStatus = target.status();
    String code = "ORDER_ALREADY_CLOSED";
    if (active) {
      // 3. 거래 정지 상태여도 취소는 허용합니다. 현재 시장 규칙을 변경하거나 재계산하지 않습니다.
      IndexedOrderBook book = books.get(target.marketId());
      if (book == null) throw new IllegalStateException("취소 시장이 메모리에 없습니다.");
      memory = book.get(target.id());
      var rows = mapper.findActiveOrdersByIds(List.of(target.id()));
      if (rows.size() != 1) throw new IllegalStateException("취소 대상 DB 주문 누락");
      verifySameOrder(memory, rows.getFirst().order());
      if (target
              .reservedAmount()
              .compareTo(reservation(memory, memory.remainingQuantity(), book.rules()))
          != 0) throw new IllegalStateException("취소 예약 금액 불일치");
      canceled = canceled.add(target.remainingQuantity());
      resultStatus = "CANCELED";
      code = "ORDER_CANCELED";
    }
    mapper.insertCommand(command, code, true);
    if (!active) matchingReplay.recordNoChange(command.sequence(), command.id(), code);
    if (active) {
      matchingReplay.recordCancellation(
          command.sequence(), command.id(), memory, books.get(target.marketId()));
      // 4. 남은 예약을 전부 해제하고 주문 상태를 같은 트랜잭션에 저장합니다.
      ledger.post(
          command,
          1,
          "ORDER_CANCEL_RELEASE",
          target.id(),
          null,
          List.of(
              entry(
                  accountId,
                  target.reservedAsset(),
                  LedgerWriter.Bucket.RESERVED,
                  target.reservedAmount().negate()),
              entry(
                  accountId,
                  target.reservedAsset(),
                  LedgerWriter.Bucket.AVAILABLE,
                  target.reservedAmount())));
      MatchPlan.OrderResult result =
          new MatchPlan.OrderResult(
              target.id(),
              target.filledQuantity(),
              canceled,
              BigDecimal.ZERO,
              OrderStatus.CANCELED);
      if (mapper.updateOrder(command, result, BigDecimal.ZERO) != 1)
        throw new IllegalStateException("취소 저장 실패");
    }
    OrderOutcome outcome =
        new OrderOutcome(
            command.id(),
            code,
            target.id(),
            resultStatus,
            target.filledQuantity().toPlainString(),
            canceled.toPlainString(),
            "0",
            command.rootUuid(),
            command.executionUuid());
    log.info("ORDER_CANCEL_STAGED order_id={} code={}", target.id(), code);
    saveResult(command, outcome);
    if (admin != null) audit.committed(admin, command, before, code, true);
    // 5. 여기서는 메모리를 변경하지 않습니다. 실제 커밋 후 거래 스레드가 제거합니다.
    return new CommittedOrder(outcome, null, null, command.sequence(), memory);
  }

  CommittedOrder changeMarketOnEngine(
      AdminMarketChange request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      Map<UUID, IndexedOrderBook> books,
      long expectedSequence) {
    return transaction.execute(
        tx -> {
          TradingRows.EngineState state = mapper.lockEngine();
          verifyOwnership(state, token);
          if (state.sequence() != expectedSequence)
            throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
          if (!marketAdmin.canChange(
              request.adminId(), request.actorId(), request.action().permission()))
            throw new OrderRequestException("ADMIN_MARKET_FORBIDDEN");
          String payloadHash =
              digest(
                  request.action().commandType()
                      + "|v1|"
                      + request.marketId()
                      + "|"
                      + request.reason());
          var saved = mapper.findCommand(request.actorId(), request.requestId());
          if (saved != null) {
            if (!saved.payloadHash().equals(payloadHash))
              throw new OrderRequestException("IDEMPOTENCY_KEY_CONFLICT");
            return new CommittedOrder(
                json.readValue(saved.responseBody(), OrderOutcome.class),
                null,
                null,
                state.sequence());
          }
          var command =
              new TradingRows.Command(
                  UUID.randomUUID(),
                  request.actorId(),
                  request.requestId(),
                  payloadHash,
                  Math.addExact(state.sequence(), 1),
                  UUID.fromString(trace.rootUuid()),
                  UUID.fromString(trace.uuid()),
                  trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
                  receivedAt,
                  Instant.now().truncatedTo(ChronoUnit.MICROS),
                  request.action().commandType());
          org.slf4j.MDC.put("transaction.id", command.id().toString());
          org.slf4j.MDC.put("command.sequence", Long.toString(command.sequence()));
          String before = marketAdmin.lockStatus(request.marketId());
          String after = before;
          String code;
          boolean succeeded = false;
          if (before == null) code = "MARKET_NOT_FOUND";
          else if (before.equals(request.action().targetStatus())) {
            code = "MARKET_ALREADY_" + before;
            succeeded = true;
          } else {
            // 재개 전에 기존 주문장과 현재 규칙·자산 상태가 일치하는지 확인합니다.
            if (request.action() == AdminMarketChange.Action.RESUME
                && !readyToResume(request.marketId(), books)) code = "MARKET_NOT_READY";
            else {
              after = request.action().targetStatus();
              if (marketAdmin.updateStatus(request.marketId(), after, command.recordedAt()) != 1)
                throw new IllegalStateException("시장 상태 저장 실패");
              code =
                  request.action() == AdminMarketChange.Action.PAUSE
                      ? "MARKET_PAUSED"
                      : "MARKET_RESUMED";
              succeeded = true;
            }
          }
          var outcome =
              new OrderOutcome(
                  command.id(),
                  code,
                  null,
                  after,
                  null,
                  null,
                  null,
                  command.rootUuid(),
                  command.executionUuid(),
                  request.marketId());
          mapper.insertCommand(command, code, succeeded);
          mapper.insertResult(command.id(), json.writeValueAsString(outcome));
          audit.marketCommitted(request, command, before, after, code, succeeded);
          if (mapper.advanceEngine(command.sequence()) != 1)
            throw new IllegalStateException("엔진 순번 저장 실패");
          log.info("MARKET_STATUS_STAGED market_id={} code={}", request.marketId(), code);
          // 시장 상태는 신규 주문 때 DB에서 읽습니다. 기존 메모리 주문장은 그대로 유지합니다.
          return new CommittedOrder(outcome, null, null, command.sequence());
        });
  }

  private boolean readyToResume(UUID marketId, Map<UUID, IndexedOrderBook> books) {
    var market = mapper.findMarket(marketId);
    var book = books.get(marketId);
    if (market == null || book == null || !market.baseEnabled() || !market.quoteEnabled())
      return false;
    try {
      return book.rules().equals(market.rules());
    } catch (IllegalArgumentException error) {
      return false;
    }
  }

  private void verifyOwnership(TradingRows.EngineState state, EngineToken token) {
    if (token == null) {
      if (state.owner() != null) throw new IllegalStateException("ENGINE_OWNED: 거래 큐를 통해 접수하세요.");
    } else if (!token.owner().equals(state.owner()) || token.epoch() != state.epoch()) {
      throw new IllegalStateException("ENGINE_FENCE_CHANGED");
    }
  }

  private CommittedOrder execute(
      PlaceOrder request,
      TraceContext trace,
      Instant receivedAt,
      EngineToken token,
      Map<UUID, IndexedOrderBook> books,
      long expectedSequence) {
    // 1. 소유권과 DB 순번을 확인합니다. 메모리와 DB가 다르면 후속 거래를 중지합니다.
    TradingRows.EngineState state = mapper.lockEngine();
    verifyOwnership(state, token);
    long previousSequence = state.sequence();
    if (token != null && expectedSequence != previousSequence)
      throw new IllegalStateException("ENGINE_SEQUENCE_MISMATCH");
    TradingRows.Customer customer = mapper.findCustomer(request.actorId());
    if (customer == null) throw new OrderRequestException("활성 고객 인증 주체가 아닙니다.");
    String payloadHash = hash(request);
    TradingRows.SavedCommand saved = mapper.findCommand(request.actorId(), request.requestId());
    if (saved != null) {
      if (!saved.payloadHash().equals(payloadHash)) {
        throw new OrderRequestException("IDEMPOTENCY_KEY_CONFLICT");
      }
      OrderOutcome replay = json.readValue(saved.responseBody(), OrderOutcome.class);
      log.info("ORDER_REPLAYED command_id={}", replay.commandId());
      return new CommittedOrder(replay, null, null, previousSequence);
    }

    compliance.identity(request.actorId(), request.requestId(), payloadHash);

    // 재요청 결과는 위에서 반환합니다. 제한 거절은 새 명령·알림·잔고 변경을 만들지 않습니다.
    if (kafkaBacklog.full()) throw new OrderRequestException("KAFKA_BACKLOG_FULL");

    // 2. 새 명령을 만들고 시장 규칙과 사용 가능한 잔고를 확인합니다.
    TradingRows.Command command =
        new TradingRows.Command(
            UUID.randomUUID(),
            request.actorId(),
            request.requestId(),
            payloadHash,
            Math.addExact(previousSequence, 1),
            UUID.fromString(trace.rootUuid()),
            UUID.fromString(trace.uuid()),
            trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
            receivedAt,
            Instant.now().truncatedTo(ChronoUnit.MICROS));
    org.slf4j.MDC.put("transaction.id", command.id().toString());
    org.slf4j.MDC.put("command.sequence", Long.toString(command.sequence()));
    if (!customer.status().equals("ACTIVE")) return reject(command, "ACCOUNT_TRADING_BLOCKED");
    TradingRows.Market market = mapper.findMarket(request.marketId());
    if (market == null) return reject(command, "MARKET_NOT_FOUND");
    if (!market.status().equals("OPEN") || !market.baseEnabled() || !market.quoteEnabled()) {
      return reject(command, "MARKET_PAUSED");
    }
    MarketRules rules = market.rules();
    LimitOrder incoming;
    BigDecimal initialReservation;
    try {
      incoming =
          new LimitOrder(
              UUID.randomUUID(),
              customer.id(),
              market.marketId(),
              rules.version(),
              request.side(),
              request.price(),
              request.quantity(),
              request.quantity(),
              command.sequence());
      rules.validateOrder(incoming);
      initialReservation = reservation(incoming, incoming.remainingQuantity(), rules);
      requireStorable(initialReservation);
    } catch (IllegalArgumentException error) {
      return reject(command, "INVALID_ORDER");
    }
    String reservedAsset = incoming.side() == Side.BUY ? market.quoteAsset() : market.baseAsset();
    BigDecimal available = mapper.available(customer.id(), reservedAsset);
    if (available == null || available.compareTo(initialReservation) < 0) {
      var rejected = reject(command, "INSUFFICIENT_BALANCE");
      balanceDecision.record(
          command.sequence(), command.id(), incoming, rules, available, initialReservation, false);
      return rejected;
    }
    UUID feeAccount = configuredFeeAccount();

    // 3. 엔진 실행 시 메모리 가격 인덱스로 계산하고, 바뀔 주문만 DB에서 잠급니다.
    List<TradingRows.ActiveOrder> existing;
    MatchPlan plan;
    OrderBookView calculationBook;
    if (books == null) {
      // 엔진이 꺼져 있을 때만 사용하는 DB 기반 검증 경로입니다.
      existing = mapper.findActiveOrders(market.marketId());
      List<LimitOrder> activeOrders = new ArrayList<>();
      for (TradingRows.ActiveOrder row : existing) activeOrders.add(row.order());
      calculationBook = new OrderBookSnapshot(rules, activeOrders);
      plan = matching.plan(incoming, calculationBook);
    } else {
      IndexedOrderBook book = books.get(market.marketId());
      if (book == null || !book.rules().equals(rules)) {
        throw new IllegalStateException("시장 추가 또는 규칙 변경 후 엔진 재복구가 필요합니다.");
      }
      calculationBook = book;
      long matchingStarted = System.nanoTime();
      try {
        plan = matching.plan(incoming, book);
      } finally {
        metrics.recordMatching(matchingStarted);
      }
      existing = loadMatchedOrders(plan);
      for (TradingRows.ActiveOrder row : existing) verifySameOrder(book.get(row.id()), row.order());
    }
    Map<UUID, LimitOrder> orders = new HashMap<>();
    Map<UUID, BigDecimal> held = new HashMap<>();
    for (TradingRows.ActiveOrder row : existing) {
      verifyReservation(row, market, rules);
      orders.put(row.id(), row.order());
      held.put(row.id(), row.reservedAmount());
    }
    orders.put(incoming.id(), incoming);
    held.put(incoming.id(), initialReservation);

    log.info("MATCH_PLAN_CREATED trade_count={}", plan.trades().size());
    // 4. 새 주문 대금 또는 판매 자산을 예약하고 같은 증감을 원장에 남깁니다.
    mapper.insertCommand(command, "ORDER_ACCEPTED", true);
    balanceDecision.record(
        command.sequence(), command.id(), incoming, rules, available, initialReservation, true);
    matchingReplay.record(command.sequence(), command.id(), incoming, calculationBook, plan);
    mapper.ensureBalance(customer.id(), reservedAsset);
    mapper.insertOrder(command, incoming, reservedAsset, initialReservation);
    int operationIndex = 1;
    ledger.post(
        command,
        operationIndex,
        "ORDER_RESERVE",
        incoming.id(),
        null,
        List.of(
            entry(
                customer.id(),
                reservedAsset,
                LedgerWriter.Bucket.AVAILABLE,
                initialReservation.negate()),
            entry(customer.id(), reservedAsset, LedgerWriter.Bucket.RESERVED, initialReservation)));
    log.info("ORDER_RESERVED order_id={}", incoming.id());

    // 5. 각 체결의 자산 이동과 수수료를 기록합니다.
    for (MatchPlan.Trade trade : plan.trades()) {
      UUID tradeId = UUID.randomUUID();
      LimitOrder buyer = orders.get(trade.buyerOrderId());
      LimitOrder seller = orders.get(trade.sellerOrderId());
      BigDecimal buyerPayment = trade.quoteAmount().add(trade.buyerFee());
      BigDecimal sellerReceipt = trade.quoteAmount().subtract(trade.sellerFee());
      BigDecimal fees = trade.buyerFee().add(trade.sellerFee());
      mapper.insertTrade(command, market.marketId(), tradeId, trade);
      mapper.insertAccountTrades(command, tradeId, buyer.accountId(), seller.accountId());
      mapper.insertHistoryDelivery(command, tradeId);
      ledger.post(
          command,
          ++operationIndex,
          "TRADE_SETTLEMENT",
          null,
          tradeId,
          List.of(
              entry(
                  buyer.accountId(),
                  market.quoteAsset(),
                  LedgerWriter.Bucket.RESERVED,
                  buyerPayment.negate()),
              entry(
                  seller.accountId(),
                  market.quoteAsset(),
                  LedgerWriter.Bucket.AVAILABLE,
                  sellerReceipt),
              entry(feeAccount, market.quoteAsset(), LedgerWriter.Bucket.AVAILABLE, fees),
              entry(
                  seller.accountId(),
                  market.baseAsset(),
                  LedgerWriter.Bucket.RESERVED,
                  trade.quantity().negate()),
              entry(
                  buyer.accountId(),
                  market.baseAsset(),
                  LedgerWriter.Bucket.AVAILABLE,
                  trade.quantity())));
      held.put(buyer.id(), held.get(buyer.id()).subtract(buyerPayment));
      held.put(seller.id(), held.get(seller.id()).subtract(trade.quantity()));
      log.info("TRADE_STAGED trade_id={}", tradeId);
    }

    // 6. 남은 주문에 필요한 예약만 유지하고 초과분을 사용 가능 잔고로 돌려줍니다.
    List<MatchPlan.OrderResult> results = new ArrayList<>(plan.makerOrders());
    results.add(plan.incomingOrder());
    for (MatchPlan.OrderResult result : results) {
      LimitOrder order = orders.get(result.orderId());
      BigDecimal required = reservation(order, result.remainingQuantity(), rules);
      BigDecimal release = held.get(order.id()).subtract(required);
      if (release.signum() < 0) throw new IllegalStateException("주문 예약량이 부족합니다.");
      if (release.signum() > 0) {
        String asset = order.side() == Side.BUY ? market.quoteAsset() : market.baseAsset();
        String type =
            result.status() == OrderStatus.CANCELED
                ? "ORDER_CANCEL_RELEASE"
                : "RESERVATION_RELEASE";
        ledger.post(
            command,
            ++operationIndex,
            type,
            order.id(),
            null,
            List.of(
                entry(order.accountId(), asset, LedgerWriter.Bucket.RESERVED, release.negate()),
                entry(order.accountId(), asset, LedgerWriter.Bucket.AVAILABLE, release)));
      }
      if (mapper.updateOrder(command, result, required) != 1)
        throw new IllegalStateException("주문 갱신 실패");
    }
    MatchPlan.OrderResult result = plan.incomingOrder();
    OrderOutcome outcome =
        new OrderOutcome(
            command.id(),
            "ORDER_ACCEPTED",
            incoming.id(),
            result.status().name(),
            result.filledQuantity().toPlainString(),
            result.canceledQuantity().toPlainString(),
            result.remainingQuantity().toPlainString(),
            command.rootUuid(),
            command.executionUuid());
    // 7. 재요청 응답과 알림 대기를 저장합니다. 이 메서드 바깥에서 커밋됩니다.
    saveResult(command, outcome);
    return new CommittedOrder(outcome, incoming, plan, command.sequence());
  }

  private CommittedOrder reject(TradingRows.Command command, String code) {
    mapper.insertCommand(command, code, false);
    matchingReplay.recordNoChange(command.sequence(), command.id(), code);
    OrderOutcome result =
        new OrderOutcome(
            command.id(),
            code,
            null,
            null,
            null,
            null,
            null,
            command.rootUuid(),
            command.executionUuid());
    saveResult(command, result);
    return new CommittedOrder(result, null, null, command.sequence());
  }

  private void saveResult(TradingRows.Command command, OrderOutcome result) {
    String body = json.writeValueAsString(result);
    mapper.insertResult(command.id(), body);
    UUID eventId = UUID.randomUUID();
    mapper.insertEvent(command, eventId, body);
    UUID outboxId = UUID.randomUUID();
    mapper.insertOutbox(command, outboxId, eventId);
    mapper.insertOutboxPayload(outboxId, body);
    if (kafkaEnabled) mapper.insertKafkaDelivery(outboxId, command.sequence());
    if (mapper.advanceEngine(command.sequence()) != 1)
      throw new IllegalStateException("엔진 순번 저장 실패");
  }

  private UUID configuredFeeAccount() {
    if (feeAccountSetting.isBlank())
      throw new IllegalStateException("titan.trading.fee-account-id 설정이 필요합니다.");
    UUID feeAccount = UUID.fromString(feeAccountSetting);
    if (!mapper.isFeeAccount(feeAccount)) throw new IllegalStateException("활성 FEE 계정 설정이 필요합니다.");
    return feeAccount;
  }

  private List<TradingRows.ActiveOrder> loadMatchedOrders(MatchPlan plan) {
    List<UUID> ids = new ArrayList<>();
    for (MatchPlan.OrderResult result : plan.makerOrders()) ids.add(result.orderId());
    List<TradingRows.ActiveOrder> rows = new ArrayList<>();
    // SQL 파라미터 수가 주문 수에 따라 무한히 커지지 않도록 묶어서 읽습니다.
    for (int start = 0; start < ids.size(); start += 500) {
      rows.addAll(
          mapper.findActiveOrdersByIds(ids.subList(start, Math.min(start + 500, ids.size()))));
    }
    if (rows.size() != ids.size()) throw new IllegalStateException("체결 대상 DB 주문이 누락되었습니다.");
    return rows;
  }

  private void verifySameOrder(LimitOrder memory, LimitOrder database) {
    if (memory == null
        || !memory.accountId().equals(database.accountId())
        || !memory.marketId().equals(database.marketId())
        || memory.ruleVersion() != database.ruleVersion()
        || memory.side() != database.side()
        || memory.prioritySequence() != database.prioritySequence()
        || memory.price().compareTo(database.price()) != 0
        || memory.originalQuantity().compareTo(database.originalQuantity()) != 0
        || memory.remainingQuantity().compareTo(database.remainingQuantity()) != 0) {
      throw new IllegalStateException("메모리와 DB 주문이 일치하지 않습니다.");
    }
  }

  private void verifyReservation(
      TradingRows.ActiveOrder row, TradingRows.Market market, MarketRules rules) {
    LimitOrder order = row.order();
    String expectedAsset = order.side() == Side.BUY ? market.quoteAsset() : market.baseAsset();
    if (!row.reservedAsset().equals(expectedAsset)
        || row.reservedAmount().compareTo(reservation(order, order.remainingQuantity(), rules))
            != 0) {
      throw new IllegalStateException("기존 주문의 예약 정보가 계산값과 다릅니다.");
    }
  }

  private BigDecimal reservation(LimitOrder order, BigDecimal remaining, MarketRules rules) {
    return OrderReservation.required(order, remaining, rules);
  }

  private void requireStorable(BigDecimal amount) {
    BigDecimal normalized = amount.stripTrailingZeros();
    if (normalized.scale() > 18 || normalized.precision() - normalized.scale() > 20) {
      throw new IllegalArgumentException("예약 금액이 저장 범위를 초과했습니다.");
    }
  }

  private LedgerWriter.Entry entry(
      UUID account, String asset, LedgerWriter.Bucket bucket, BigDecimal amount) {
    return new LedgerWriter.Entry(account, asset, bucket, amount);
  }

  private String hash(PlaceOrder request) {
    String payload =
        "PLACE_ORDER|v1|"
            + request.marketId()
            + "|"
            + request.side()
            + "|"
            + request.price().stripTrailingZeros().toPlainString()
            + "|"
            + request.quantity().stripTrailingZeros().toPlainString();
    return digest(payload);
  }

  private String digest(String payload) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(payload.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }
}
