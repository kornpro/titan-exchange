package com.titanexchange.matching;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 계산용 읽기 전용 주문장입니다. 실제 DB 확정이나 주문장 갱신을 수행하지 않습니다. */
public final class OrderBookSnapshot implements OrderBookView {
  private final MarketRules rules;
  private final List<LimitOrder> buys;
  private final List<LimitOrder> sells;
  private final Set<UUID> orderIds;
  private final long latestPrioritySequence;

  public OrderBookSnapshot(MarketRules rules, List<LimitOrder> activeOrders) {
    this.rules = Objects.requireNonNull(rules, "시장 규칙이 필요합니다.");
    List<LimitOrder> buys = new ArrayList<>();
    List<LimitOrder> sells = new ArrayList<>();
    Set<UUID> ids = new HashSet<>();
    Set<Long> sequences = new HashSet<>();
    long latestSequence = 0;

    for (LimitOrder order : activeOrders) {
      rules.validateOrder(order);
      if (!ids.add(order.id()) || !sequences.add(order.prioritySequence())) {
        throw new IllegalArgumentException("주문 ID 또는 접수 순번이 중복되었습니다.");
      }
      latestSequence = Math.max(latestSequence, order.prioritySequence());
      if (order.side() == Side.BUY) {
        buys.add(order);
      } else {
        sells.add(order);
      }
    }

    // 매수는 높은 가격부터, 매도는 낮은 가격부터. 같은 가격은 먼저 접수한 주문부터.
    buys.sort(
        Comparator.comparing(LimitOrder::price)
            .reversed()
            .thenComparingLong(LimitOrder::prioritySequence));
    sells.sort(
        Comparator.comparing(LimitOrder::price).thenComparingLong(LimitOrder::prioritySequence));
    if (!buys.isEmpty()
        && !sells.isEmpty()
        && buys.getFirst().price().compareTo(sells.getFirst().price()) >= 0) {
      throw new IllegalArgumentException("이미 교차한 매수/매도 주문이 있습니다. 주문장 복구를 확인하세요.");
    }
    this.buys = List.copyOf(buys);
    this.sells = List.copyOf(sells);
    this.orderIds = Set.copyOf(ids);
    this.latestPrioritySequence = latestSequence;
  }

  public MarketRules rules() {
    return rules;
  }

  public List<LimitOrder> oppositeOrders(Side incomingSide) {
    if (incomingSide == Side.BUY) {
      return sells;
    }
    return buys;
  }

  public boolean containsOrder(UUID orderId) {
    return orderIds.contains(orderId);
  }

  public long latestPrioritySequence() {
    return latestPrioritySequence;
  }
}
