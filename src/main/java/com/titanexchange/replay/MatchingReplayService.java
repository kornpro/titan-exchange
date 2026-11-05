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
  private final JsonMapper json = JsonMapper.builder().build();
  private final Semaphore slot = new Semaphore(1);

  public MatchingReplayService(
      MatchingReplayMapper mapper,
      @Value("${titan.trading.record-matching-replay:false}") boolean enabled) {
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
    } finally {
      slot.release();
    }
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
