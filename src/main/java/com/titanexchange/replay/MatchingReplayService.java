package com.titanexchange.replay;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.matching.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 주문 한 건의 계산 입력을 보관하고 같은 계산기로 다시 확인하는 선택형 진단입니다. */
@Service
public class MatchingReplayService {
  private static final int MAX_ORDERS = 1000;
  private static final Set<String> NO_CHANGE_CODES =
      Set.of(
          "ORDER_ALREADY_CLOSED",
          "ORDER_NOT_FOUND",
          "ACCOUNT_TRADING_BLOCKED",
          "MARKET_NOT_FOUND",
          "MARKET_PAUSED",
          "INVALID_ORDER",
          "INSUFFICIENT_BALANCE");
  private static final int MAX_BYTES = 2_000_000;
  private final MatchingReplayMapper mapper;
  private final boolean enabled;
  private final org.springframework.transaction.support.TransactionTemplate read;
  private final JsonMapper json = JsonSupport.mapper();
  private final Semaphore slot = new Semaphore(1);

  public MatchingReplayService(
      MatchingReplayMapper mapper,
      @Value("${titan.trading.record-matching-replay:false}") boolean enabled,
      org.springframework.transaction.PlatformTransactionManager manager) {
    read = new org.springframework.transaction.support.TransactionTemplate(manager);
    read.setPropagationBehavior(
        org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    read.setIsolationLevel(
        org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
    read.setReadOnly(true);
    read.setTimeout(10);
    this.mapper = mapper;
    this.enabled = enabled;
  }

  public record Case(
      LimitOrder incoming, MarketRules rules, List<LimitOrder> orders, MatchPlan expected) {}

  public record Comparison(String status, long sequence, int trades, boolean selfTradePrevented) {}

  /** 반드시 주문의 DB 트랜잭션 안에서 호출합니다. 실패하면 거래도 함께 롤백됩니다. */
  public void record(
      long sequence, UUID command, LimitOrder incoming, OrderBookView book, MatchPlan plan) {
    if (!enabled) return;
    List<LimitOrder> orders = snapshotOrders(book);
    String body = json.writeValueAsString(new Case(incoming, book.rules(), orders, plan));
    requireSize(body);
    mapper.insert(sequence, command, body, checksum(body));
  }

  public record Cancellation(
      long sequence, LimitOrder target, MarketRules rules, List<LimitOrder> orders) {}

  public void recordCancellation(
      long sequence, UUID command, LimitOrder target, OrderBookView book) {
    if (!enabled) return;
    String body =
        json.writeValueAsString(
            new Cancellation(sequence, target, book.rules(), snapshotOrders(book)));
    requireSize(body);
    mapper.insertCancellation(sequence, command, body, checksum(body));
  }

  public record NoChange(long sequence, String code, List<LimitOrder> orders) {}

  /** 시장을 찾지 못한 거절도 있으므로 전체 활성 주문을 제한된 크기로 기록합니다. */
  public void recordNoChange(long sequence, UUID command, String code) {
    if (!enabled) return;
    if (!NO_CHANGE_CODES.contains(code))
      throw new IllegalArgumentException("MATCHING_REPLAY_UNSUPPORTED_CODE");
    List<LimitOrder> orders = mapper.activeOrders();
    if (orders.size() > MAX_ORDERS) throw new IllegalStateException("MATCHING_REPLAY_LIMIT");
    String body = json.writeValueAsString(new NoChange(sequence, code, orders));
    requireSize(body);
    mapper.insertNoChange(sequence, command, body, checksum(body));
  }

  private List<LimitOrder> snapshotOrders(OrderBookView book) {
    List<LimitOrder> orders = new ArrayList<>();
    for (Side side : Side.values()) {
      for (LimitOrder order : book.oppositeOrders(side)) {
        if (orders.size() == MAX_ORDERS) throw new IllegalStateException("MATCHING_REPLAY_LIMIT");
        orders.add(order);
      }
    }
    return orders;
  }

  public Comparison compare(long sequence) {
    if (sequence < 1) throw new IllegalArgumentException("MATCHING_REPLAY_REQUEST_INVALID");
    if (!slot.tryAcquire()) throw new IllegalStateException("MATCHING_REPLAY_BUSY");
    try {
      var entry = mapper.find(sequence);
      if (entry == null) throw new NoSuchElementException("MATCHING_REPLAY_NOT_FOUND");
      return calculate(sequence, entry);
    } finally {
      slot.release();
    }
  }

  private Comparison calculate(long sequence, MatchingReplayMapper.Entry entry) {
    Case saved = decode(entry);
    var book = new OrderBookSnapshot(saved.rules(), saved.orders());
    MatchPlan actual = new MatchingEngine().plan(saved.incoming(), book);
    return new Comparison(
        samePlan(actual, saved.expected()) ? "MATCH" : "MISMATCH",
        sequence,
        actual.trades().size(),
        actual.selfTradePrevented());
  }

  private Case decode(MatchingReplayMapper.Entry entry) {
    verify(entry);
    Case saved = json.readValue(entry.body(), Case.class);
    if (saved.orders().size() > MAX_ORDERS)
      throw new IllegalStateException("MATCHING_REPLAY_LIMIT");
    return saved;
  }

  private void verify(MatchingReplayMapper.Entry entry) {
    requireSize(entry.body());
    if (!checksum(entry.body()).equals(entry.checksum()))
      throw new IllegalStateException("MATCHING_REPLAY_CHECKSUM_MISMATCH");
  }

  public record Chain(String status, long from, long through, int completed, Long stoppedAt) {}

  /** 같은 시장의 신규 주문과 활성 주문 취소를 연속 재생합니다. 지원하지 않는 명령은 건너뛰지 않습니다. */
  public Chain compareChain(long from, long through) {
    if (from < 1 || through < from || through - from >= 100)
      throw new IllegalArgumentException("MATCHING_REPLAY_RANGE_INVALID");
    if (!slot.tryAcquire()) throw new IllegalStateException("MATCHING_REPLAY_BUSY");
    try {
      return read.execute(status -> inspectChain(from, through));
    } finally {
      slot.release();
    }
  }

  private Chain inspectChain(long from, long through) {
    Map<Long, String> commands = new HashMap<>();
    for (var command : mapper.commands(from, through))
      commands.put(command.sequence(), command.resultCode());
    IndexedOrderBook carried = null;
    long bytes = 0;
    int completed = 0;
    for (int offset = 0; offset <= through - from; offset++) {
      long sequence = from + offset;
      if (!commands.containsKey(sequence))
        return new Chain("COMMAND_NOT_FOUND", from, through, completed, sequence);
      String code = commands.get(sequence);
      boolean cancel = "ORDER_CANCELED".equals(code);
      boolean noChange = NO_CHANGE_CODES.contains(code);
      if (!cancel && !noChange && !"ORDER_ACCEPTED".equals(code))
        return new Chain("UNSUPPORTED_COMMAND", from, through, completed, sequence);
      MatchingReplayMapper.Entry entry;
      if (noChange) entry = mapper.findNoChange(sequence);
      else if (cancel) entry = mapper.findCancellation(sequence);
      else entry = mapper.find(sequence);
      if (entry == null) return new Chain("NOT_RECORDED", from, through, completed, sequence);
      bytes += entry.body().getBytes(StandardCharsets.UTF_8).length;
      if (bytes > 20_000_000) throw new IllegalStateException("MATCHING_REPLAY_BATCH_LIMIT");
      try {
        if (noChange) {
          verify(entry);
          NoChange saved = json.readValue(entry.body(), NoChange.class);
          if (saved.sequence() != sequence
              || !code.equals(saved.code())
              || saved.orders().size() > MAX_ORDERS)
            return new Chain("RECORD_INVALID", from, through, completed, sequence);
          if (carried == null)
            return new Chain("START_STATE_REQUIRED", from, through, completed, sequence);
          Set<UUID> ids = new HashSet<>();
          Set<Long> priorities = new HashSet<>();
          List<LimitOrder> marketOrders = new ArrayList<>();
          for (var order : saved.orders()) {
            if (!ids.add(order.id()) || !priorities.add(order.prioritySequence()))
              return new Chain("RECORD_INVALID", from, through, completed, sequence);
            if (order.marketId().equals(carried.rules().marketId())) marketOrders.add(order);
          }
          if (!sameOrders(carried, marketOrders))
            return new Chain("STATE_MISMATCH", from, through, completed, sequence);
          // 거절 판단을 다시 내리는 것이 아니라, 현재 재생 시장의 주문장 불변만 확인합니다.
          completed++;
          continue;
        }
        Case saved = null;
        Cancellation cancellation = null;
        MarketRules rules;
        List<LimitOrder> orders;
        if (cancel) {
          verify(entry);
          cancellation = json.readValue(entry.body(), Cancellation.class);
          if (cancellation.sequence() != sequence || cancellation.orders().size() > MAX_ORDERS)
            return new Chain("RECORD_INVALID", from, through, completed, sequence);
          rules = cancellation.rules();
          orders = cancellation.orders();
        } else {
          saved = decode(entry);
          if (saved.incoming().prioritySequence() != sequence)
            return new Chain("RECORD_INVALID", from, through, completed, sequence);
          rules = saved.rules();
          orders = saved.orders();
        }
        new OrderBookSnapshot(rules, orders);
        if (carried == null) {
          carried = new IndexedOrderBook(rules);
          for (var order : orders) carried.restore(order);
          carried.verifyUncrossed();
        } else {
          if (!carried.rules().equals(rules))
            return new Chain("RULES_CHANGED", from, through, completed, sequence);
          if (!sameOrders(carried, orders))
            return new Chain("STATE_MISMATCH", from, through, completed, sequence);
        }
        if (cancel) {
          var target = carried.get(cancellation.target().id());
          if (target == null || !normalized(target).equals(normalized(cancellation.target())))
            return new Chain("STATE_MISMATCH", from, through, completed, sequence);
          // 진단용 메모리 주문장에서만 제거합니다. 실제 잔고는 변경하지 않습니다.
          carried.cancel(target, sequence);
        } else {
          MatchPlan actual = new MatchingEngine().plan(saved.incoming(), carried);
          if (!samePlan(actual, saved.expected()))
            return new Chain("MISMATCH", from, through, completed, sequence);
          carried.apply(saved.incoming(), actual);
        }
        completed++;
      } catch (RuntimeException invalidRecord) {
        return new Chain("RECORD_INVALID", from, through, completed, sequence);
      }
    }
    return new Chain("MATCH", from, through, completed, null);
  }

  private boolean sameOrders(IndexedOrderBook carried, List<LimitOrder> recorded) {
    if (carried.size() != recorded.size()) return false;
    for (var order : recorded) {
      var actual = carried.get(order.id());
      if (actual == null || !normalized(actual).equals(normalized(order))) return false;
    }
    return true;
  }

  private LimitOrder normalized(LimitOrder order) {
    return new LimitOrder(
        order.id(),
        order.accountId(),
        order.marketId(),
        order.ruleVersion(),
        order.side(),
        order.price().stripTrailingZeros(),
        order.originalQuantity().stripTrailingZeros(),
        order.remainingQuantity().stripTrailingZeros(),
        order.prioritySequence());
  }

  private boolean samePlan(MatchPlan actual, MatchPlan expected) {
    return normalized(actual).equals(normalized(expected));
  }

  private MatchPlan normalized(MatchPlan plan) {
    List<MatchPlan.OrderResult> makers = new ArrayList<>();
    for (var maker : plan.makerOrders()) makers.add(normalized(maker));
    List<MatchPlan.Trade> trades = new ArrayList<>();
    for (var trade : plan.trades()) {
      trades.add(
          new MatchPlan.Trade(
              trade.matchIndex(),
              trade.makerOrderId(),
              trade.takerOrderId(),
              trade.buyerOrderId(),
              trade.sellerOrderId(),
              trade.makerSide(),
              trade.price().stripTrailingZeros(),
              trade.quantity().stripTrailingZeros(),
              trade.quoteAmount().stripTrailingZeros(),
              trade.buyerFee().stripTrailingZeros(),
              trade.sellerFee().stripTrailingZeros()));
    }
    return new MatchPlan(
        plan.marketId(),
        plan.ruleVersion(),
        normalized(plan.incomingOrder()),
        makers,
        trades,
        plan.selfTradePrevented());
  }

  private MatchPlan.OrderResult normalized(MatchPlan.OrderResult order) {
    return new MatchPlan.OrderResult(
        order.orderId(),
        order.filledQuantity().stripTrailingZeros(),
        order.canceledQuantity().stripTrailingZeros(),
        order.remainingQuantity().stripTrailingZeros(),
        order.status());
  }

  public record Row(long sequence, String status, Integer trades) {}

  public record Batch(String status, long from, long through, List<Row> rows) {}

  /** 각 명령의 당시 입력을 따로 재계산합니다. 앞 계산의 상태를 다음 명령에 넘기지 않습니다. */
  public Batch compareRange(long from, long through) {
    if (from < 1 || through < from || through - from >= 100)
      throw new IllegalArgumentException("MATCHING_REPLAY_RANGE_INVALID");
    if (!slot.tryAcquire()) throw new IllegalStateException("MATCHING_REPLAY_BUSY");
    try {
      return read.execute(status -> inspectRange(from, through));
    } finally {
      slot.release();
    }
  }

  private Batch inspectRange(long from, long through) {
    Map<Long, String> commands = new HashMap<>();
    for (var command : mapper.commands(from, through))
      commands.put(command.sequence(), command.resultCode());
    List<Row> rows = new ArrayList<>();
    long bytes = 0;
    // 덧셈 오버플로를 피하려고 순번 대신 작은 범위의 offset을 사용합니다.
    for (int offset = 0; offset <= through - from; offset++) {
      long sequence = from + offset;
      if (!commands.containsKey(sequence)) {
        rows.add(new Row(sequence, "COMMAND_NOT_FOUND", null));
        continue;
      }
      if (!"ORDER_ACCEPTED".equals(commands.get(sequence))) {
        rows.add(new Row(sequence, "NOT_APPLICABLE", null));
        continue;
      }
      var entry = mapper.find(sequence);
      if (entry == null) {
        rows.add(new Row(sequence, "NOT_RECORDED", null));
        continue;
      }
      bytes += entry.body().getBytes(StandardCharsets.UTF_8).length;
      if (bytes > 20_000_000) throw new IllegalStateException("MATCHING_REPLAY_BATCH_LIMIT");
      try {
        var compared = calculate(sequence, entry);
        rows.add(new Row(sequence, compared.status(), compared.trades()));
      } catch (RuntimeException invalidRecord) {
        // DB 읽기 오류는 이 블록 밖으로 전파합니다. 손상된 입력만 행 단위로 표시합니다.
        rows.add(new Row(sequence, "RECORD_INVALID", null));
      }
    }
    String summary = "NO_APPLICABLE";
    if (rows.stream().anyMatch(row -> row.status().equals("MATCH"))) summary = "MATCH";
    if (rows.stream()
        .anyMatch(
            row -> row.status().equals("NOT_RECORDED") || row.status().equals("COMMAND_NOT_FOUND")))
      summary = "INCOMPLETE";
    if (rows.stream().anyMatch(row -> row.status().equals("MISMATCH"))) summary = "MISMATCH";
    if (rows.stream().anyMatch(row -> row.status().equals("RECORD_INVALID")))
      summary = "RECORD_INVALID";
    return new Batch(summary, from, through, List.copyOf(rows));
  }

  private static void requireSize(String body) {
    if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
      throw new IllegalStateException("MATCHING_REPLAY_LIMIT");
  }

  private static String checksum(String body) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
