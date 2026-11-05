package com.titanexchange.replay;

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
  private static final int MAX_BYTES = 2_000_000;
  private final MatchingReplayMapper mapper;
  private final boolean enabled;
  private final org.springframework.transaction.support.TransactionTemplate read;
  private final JsonMapper json = JsonMapper.builder().build();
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
    List<LimitOrder> orders = new ArrayList<>();
    for (Side side : Side.values()) {
      for (LimitOrder order : book.oppositeOrders(side)) {
        if (orders.size() == MAX_ORDERS) throw new IllegalStateException("MATCHING_REPLAY_LIMIT");
        orders.add(order);
      }
    }
    String body = json.writeValueAsString(new Case(incoming, book.rules(), orders, plan));
    requireSize(body);
    mapper.insert(sequence, command, body, checksum(body));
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
    requireSize(entry.body());
    if (!checksum(entry.body()).equals(entry.checksum()))
      throw new IllegalStateException("MATCHING_REPLAY_CHECKSUM_MISMATCH");
    Case saved = json.readValue(entry.body(), Case.class);
    if (saved.orders().size() > MAX_ORDERS)
      throw new IllegalStateException("MATCHING_REPLAY_LIMIT");
    var book = new OrderBookSnapshot(saved.rules(), saved.orders());
    MatchPlan actual = new MatchingEngine().plan(saved.incoming(), book);
    return new Comparison(
        actual.equals(saved.expected()) ? "MATCH" : "MISMATCH",
        sequence,
        actual.trades().size(),
        actual.selfTradePrevented());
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
