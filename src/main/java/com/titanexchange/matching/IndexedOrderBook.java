package com.titanexchange.matching;

import java.math.BigDecimal;
import java.util.*;

/** 복구 이후 거래 스레드 하나만 읽고 변경하는 가격/주문 ID 인덱스입니다. */
public final class IndexedOrderBook implements OrderBookView {
  private final MarketRules rules;
  private final NavigableMap<BigDecimal, NavigableMap<Long, LimitOrder>> buys =
      new TreeMap<>(Comparator.reverseOrder());
  private final NavigableMap<BigDecimal, NavigableMap<Long, LimitOrder>> sells = new TreeMap<>();
  private final Map<UUID, LimitOrder> orders = new HashMap<>();
  private final Set<Long> sequences = new HashSet<>();
  private long latestSequence;

  public IndexedOrderBook(MarketRules rules) {
    this.rules = Objects.requireNonNull(rules);
  }

  public MarketRules rules() {
    return rules;
  }

  public boolean containsOrder(UUID id) {
    return orders.containsKey(id);
  }

  public long latestPrioritySequence() {
    return latestSequence;
  }

  public LimitOrder get(UUID id) {
    return orders.get(id);
  }

  public int size() {
    return orders.size();
  }

  public void restore(LimitOrder order) {
    rules.validateOrder(order);
    if (orders.containsKey(order.id()) || sequences.contains(order.prioritySequence())) {
      throw new IllegalStateException("주문장 ID 또는 순번 중복");
    }
    var prices = order.side() == Side.BUY ? buys : sells;
    prices
        .computeIfAbsent(order.price(), price -> new TreeMap<>())
        .put(order.prioritySequence(), order);
    orders.put(order.id(), order);
    sequences.add(order.prioritySequence());
    latestSequence = Math.max(latestSequence, order.prioritySequence());
  }

  public void verifyUncrossed() {
    if (!buys.isEmpty() && !sells.isEmpty() && buys.firstKey().compareTo(sells.firstKey()) >= 0) {
      throw new IllegalStateException("복구한 주문장의 가격이 교차합니다.");
    }
  }

  public Iterable<LimitOrder> oppositeOrders(Side incomingSide) {
    var prices = incomingSide == Side.BUY ? sells : buys;
    // 전체 주문을 복사하거나 정렬하지 않고 가격 구간을 차례로 방문합니다.
    return () ->
        new Iterator<>() {
          private final Iterator<NavigableMap<Long, LimitOrder>> levels =
              prices.values().iterator();
          private Iterator<LimitOrder> current = Collections.emptyIterator();

          public boolean hasNext() {
            while (!current.hasNext() && levels.hasNext())
              current = levels.next().values().iterator();
            return current.hasNext();
          }

          public LimitOrder next() {
            if (!hasNext()) throw new NoSuchElementException();
            return current.next();
          }
        };
  }

  /** 반드시 DB 커밋 성공 이후에만 호출합니다. 실패하면 이 주문장을 폐기하고 재복구합니다. */
  public void apply(LimitOrder incoming, MatchPlan plan) {
    if (!incoming.id().equals(plan.incomingOrder().orderId())
        || containsOrder(incoming.id())
        || incoming.prioritySequence() <= latestSequence
        || !rules.marketId().equals(plan.marketId())
        || rules.version() != plan.ruleVersion()) {
      throw new IllegalStateException("이미 적용했거나 다른 신규 주문의 계획입니다.");
    }
    for (MatchPlan.OrderResult result : plan.makerOrders()) {
      LimitOrder before = orders.get(result.orderId());
      if (before == null) throw new IllegalStateException("갱신할 기존 주문이 메모리에 없습니다.");
      remove(before);
      keepRemaining(before, result);
    }
    keepRemaining(incoming, plan.incomingOrder());
    verifyUncrossed();
    latestSequence = Math.max(latestSequence, incoming.prioritySequence());
  }

  /** 취소 DB 커밋이 끝난 뒤에만 호출합니다. */
  public void cancel(LimitOrder expected, long commandSequence) {
    if (commandSequence <= latestSequence || !expected.equals(orders.get(expected.id())))
      throw new IllegalStateException("취소 대상 메모리 주문 또는 순번이 다릅니다.");
    remove(expected);
    latestSequence = commandSequence;
  }

  private void remove(LimitOrder order) {
    var prices = order.side() == Side.BUY ? buys : sells;
    var level = prices.get(order.price());
    level.remove(order.prioritySequence());
    if (level.isEmpty()) prices.remove(order.price());
    orders.remove(order.id());
    sequences.remove(order.prioritySequence());
  }

  private void keepRemaining(LimitOrder order, MatchPlan.OrderResult result) {
    if (result.remainingQuantity().signum() == 0) return;
    restore(
        new LimitOrder(
            order.id(),
            order.accountId(),
            order.marketId(),
            order.ruleVersion(),
            order.side(),
            order.price(),
            order.originalQuantity(),
            result.remainingQuantity(),
            order.prioritySequence()));
  }
}
