package com.titanexchange.trading;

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

/** 내부 주문 처리 서비스. 아직 HTTP 주문 접수에는 연결하지 않습니다. */
@Service
public class OrderTransactionService {
  private static final Logger log = LoggerFactory.getLogger(OrderTransactionService.class);
  private final TradingMapper mapper;
  private final LedgerWriter ledger;
  private final TransactionTemplate transaction;
  private final JsonMapper json = JsonMapper.builder().build();
  private final MatchingEngine matching = new MatchingEngine();
  private final String feeAccountSetting;

  public OrderTransactionService(
      TradingMapper mapper,
      LedgerWriter ledger,
      PlatformTransactionManager transactionManager,
      @Value("${titan.trading.fee-account-id:}") String feeAccountSetting) {
    this.mapper = mapper;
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
        outcome = transaction.execute(status -> execute(request, execution, receivedAt));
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

  private OrderOutcome execute(PlaceOrder request, TraceContext trace, Instant receivedAt) {
    // 1. 처리 순서를 잠그고, 인증 주체와 기존 요청 결과를 확인합니다.
    long previousSequence = mapper.lockEngine();
    TradingRows.Customer customer = mapper.findCustomer(request.actorId());
    if (customer == null) throw new IllegalArgumentException("활성 고객 인증 주체가 아닙니다.");
    String payloadHash = hash(request);
    TradingRows.SavedCommand saved = mapper.findCommand(request.actorId(), request.requestId());
    if (saved != null) {
      if (!saved.payloadHash().equals(payloadHash)) {
        throw new IllegalArgumentException("IDEMPOTENCY_KEY_CONFLICT");
      }
      OrderOutcome replay = json.readValue(saved.responseBody(), OrderOutcome.class);
      log.info("ORDER_REPLAYED command_id={}", replay.commandId());
      return replay;
    }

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
      return reject(command, "INSUFFICIENT_BALANCE");
    }
    if (feeAccountSetting.isBlank()) {
      throw new IllegalStateException("titan.trading.fee-account-id 설정이 필요합니다.");
    }
    UUID feeAccount = UUID.fromString(feeAccountSetting);
    if (!mapper.isFeeAccount(feeAccount)) throw new IllegalStateException("활성 FEE 계정 설정이 필요합니다.");

    // 3. 현재 DB 주문에서 변경 계획을 계산합니다. 아직 잔고를 움직이지 않습니다.
    List<TradingRows.ActiveOrder> existing = mapper.findActiveOrders(market.marketId());
    List<LimitOrder> activeOrders = new ArrayList<>();
    Map<UUID, LimitOrder> orders = new HashMap<>();
    Map<UUID, BigDecimal> held = new HashMap<>();
    for (TradingRows.ActiveOrder row : existing) {
      LimitOrder order = row.order();
      String expectedAsset = order.side() == Side.BUY ? market.quoteAsset() : market.baseAsset();
      BigDecimal expected = reservation(order, order.remainingQuantity(), rules);
      if (!row.reservedAsset().equals(expectedAsset)
          || row.reservedAmount().compareTo(expected) != 0) {
        throw new IllegalStateException("기존 주문의 예약 정보가 계산값과 다릅니다.");
      }
      activeOrders.add(order);
      orders.put(order.id(), order);
      held.put(order.id(), row.reservedAmount());
    }
    MatchPlan plan = matching.plan(incoming, new OrderBookSnapshot(rules, activeOrders));
    orders.put(incoming.id(), incoming);
    held.put(incoming.id(), initialReservation);

    log.info("MATCH_PLAN_CREATED trade_count={}", plan.trades().size());
    // 4. 새 주문 대금 또는 판매 자산을 예약하고 같은 증감을 원장에 남깁니다.
    mapper.insertCommand(command, "ORDER_ACCEPTED", true);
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
    return outcome;
  }

  private OrderOutcome reject(TradingRows.Command command, String code) {
    mapper.insertCommand(command, code, false);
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
    return result;
  }

  private void saveResult(TradingRows.Command command, OrderOutcome result) {
    String body = json.writeValueAsString(result);
    mapper.insertResult(command.id(), body);
    UUID eventId = UUID.randomUUID();
    mapper.insertEvent(command, eventId, body);
    UUID outboxId = UUID.randomUUID();
    mapper.insertOutbox(command, outboxId, eventId);
    mapper.insertOutboxPayload(outboxId, body);
    if (mapper.advanceEngine(command.sequence()) != 1)
      throw new IllegalStateException("엔진 순번 저장 실패");
  }

  private BigDecimal reservation(LimitOrder order, BigDecimal remaining, MarketRules rules) {
    if (remaining.signum() == 0) return BigDecimal.ZERO;
    if (order.side() == Side.SELL) return remaining;
    BigDecimal amount = order.price().multiply(remaining);
    return amount.add(rules.calculateFee(amount));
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
