package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderCheckService {
  private final OrderCheckMapper mapper;
  private final TransactionTemplate snapshot;
  private final String feeAccount;

  public OrderCheckService(
      OrderCheckMapper mapper,
      PlatformTransactionManager manager,
      @org.springframework.beans.factory.annotation.Value("${titan.trading.fee-account-id:}")
          String feeAccount) {
    this.mapper = mapper;
    this.feeAccount = feeAccount.isBlank() ? null : UUID.fromString(feeAccount).toString();
    snapshot = new TransactionTemplate(manager);
    snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    snapshot.setReadOnly(true);
    snapshot.setTimeout(10);
  }

  public OrderCheck check(UUID orderId) {
    if (orderId == null) throw new IllegalArgumentException("주문 ID가 필요합니다.");
    return snapshot.execute(status -> compare(orderId));
  }

  private OrderCheck compare(UUID orderId) {
    var order = mapper.findOrder(orderId);
    if (order == null) return null;
    var trades = mapper.tradeTotals(orderId, order.createdAt());
    var items = new ArrayList<OrderCheck.Item>();
    items.add(OrderCheck.Item.amount("누적 체결 수량", trades.quantity(), order.filledQuantity()));
    String asset = order.side().equals("BUY") ? order.quoteAsset() : order.baseAsset();
    items.add(OrderCheck.Item.text("주문 예약 자산", asset, order.reservedAsset()));
    items.add(
        OrderCheck.Item.amount("주문 예약 금액", expectedReservation(order), order.reservedAmount()));
    items.add(
        OrderCheck.Item.amount(
            "계정 예약 잔고 (같은 자산의 모든 주문)",
            mapper.reservedOrders(order.accountId(), order.reservedAsset()),
            mapper.reservedBalance(order.accountId(), order.reservedAsset())));
    items.add(
        OrderCheck.Item.amount(
            "원장 연결이 없거나 여러 개인 체결 수", BigDecimal.ZERO, BigDecimal.valueOf(trades.brokenLinks())));
    items.add(
        OrderCheck.Item.amount(
            "항목이 없거나 자산별 합계가 0이 아닌 정산 원장 수",
            BigDecimal.ZERO,
            BigDecimal.valueOf(trades.brokenLedgers())));
    items.add(
        OrderCheck.Item.amount(
            "계정·자산·잔고 구분·금액이 다른 체결 수",
            BigDecimal.ZERO,
            BigDecimal.valueOf(
                mapper.mismatchedSettlements(orderId, order.createdAt(), feeAccount))));
    var result =
        new OrderCheck(
            order.orderId(), order.checkedAt(), trades.tradeCount(), java.util.List.copyOf(items));
    LoggerFactory.getLogger(OrderCheckService.class)
        .info(
            "ORDER_RECONCILIATION_FINISHED order_id={} trade_count={} passed={}",
            orderId,
            trades.tradeCount(),
            result.passed());
    return result;
  }

  private BigDecimal expectedReservation(OrderCheckMapper.Order order) {
    if (order.side().equals("SELL")) return order.remainingQuantity();
    BigDecimal payment = order.price().multiply(order.remainingQuantity());
    // 주문 접수 당시 규칙을 사용합니다. 현재 시장의 새 규칙으로 재계산하지 않습니다.
    BigDecimal fee =
        payment.multiply(order.feeRate()).setScale(order.quoteDecimalPlaces(), RoundingMode.DOWN);
    return payment.add(fee);
  }
}
