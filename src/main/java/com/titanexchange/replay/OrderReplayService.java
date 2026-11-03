package com.titanexchange.replay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 별도 메모리에 재생하고 DB와 비교합니다. 거래·잔고·송금에는 재생 결과를 적용하지 않습니다. */
@Service
public class OrderReplayService {
  private static final int LIMIT = 10_000;
  private final OrderReplayMapper mapper;
  private final TransactionTemplate initialize;
  private final TransactionTemplate read;
  private final java.util.concurrent.Semaphore comparisonSlot =
      new java.util.concurrent.Semaphore(1);
  private final JsonMapper json = JsonMapper.builder().build();

  public record Comparison(
      String status,
      long snapshotSequence,
      long comparedSequence,
      int replayedCommands,
      int replayedOrders,
      int databaseOrders,
      int mismatches) {}

  public OrderReplayService(OrderReplayMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    initialize = new TransactionTemplate(manager);
    initialize.setTimeout(5);
    read = new TransactionTemplate(manager);
    read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    read.setReadOnly(true);
    read.setTimeout(10);
  }

  /** 엔진 시작 시 선택적으로 호출합니다. 이미 만든 기준점은 덮어쓰지 않습니다. */
  public void initialize() {
    initialize.executeWithoutResult(
        status -> {
          long sequence = mapper.lockSequence();
          if (mapper.snapshot() != null) return;
          List<String> rows = mapper.activeOrders();
          requireCapacity(rows.size());
          String body = "[" + String.join(",", rows) + "]";
          mapper.saveSnapshot(sequence, body, checksum(body));
        });
  }

  public Comparison compare() {
    if (!comparisonSlot.tryAcquire()) throw new IllegalStateException("REPLAY_COMPARISON_BUSY");
    try {
      return read.execute(status -> compareSnapshot());
    } finally {
      comparisonSlot.release();
    }
  }

  private Comparison compareSnapshot() {
    long through = mapper.sequence();
    var snapshot = mapper.snapshot();
    if (snapshot == null) return new Comparison("NOT_INITIALIZED", 0, through, 0, 0, 0, 0);
    if (snapshot.sequence() > through) throw new IllegalStateException("REPLAY_SEQUENCE_INVALID");
    Map<String, JsonNode> replayed = new HashMap<>();
    apply(replayed, snapshot);
    long cursor = snapshot.sequence();
    int commands = 0;
    while (cursor < through) {
      List<OrderReplayMapper.Entry> page = mapper.page(cursor, through);
      if (page.isEmpty()) throw new IllegalStateException("REPLAY_JOURNAL_GAP");
      for (var entry : page) {
        if (entry.sequence() != cursor + 1) throw new IllegalStateException("REPLAY_JOURNAL_GAP");
        requireCapacity(++commands);
        apply(replayed, entry);
        cursor = entry.sequence();
      }
    }
    Map<String, JsonNode> current = new HashMap<>();
    List<String> rows = mapper.activeOrders();
    requireCapacity(rows.size());
    for (String row : rows) {
      JsonNode order = json.readTree(row);
      current.put(order.get("orderId").asString(), order);
    }
    Set<String> ids = new HashSet<>(replayed.keySet());
    ids.addAll(current.keySet());
    int mismatches = 0;
    for (String id : ids) {
      if (!Objects.equals(replayed.get(id), current.get(id))) mismatches++;
    }
    return new Comparison(
        mismatches == 0 ? "MATCH" : "MISMATCH",
        snapshot.sequence(),
        through,
        commands,
        replayed.size(),
        current.size(),
        mismatches);
  }

  private void apply(Map<String, JsonNode> orders, OrderReplayMapper.Entry entry) {
    if (!checksum(entry.body()).equals(entry.checksum()))
      throw new IllegalStateException("REPLAY_CHECKSUM_MISMATCH");
    JsonNode changes = json.readTree(entry.body());
    if (!changes.isArray()) throw new IllegalStateException("REPLAY_FORMAT_INVALID");
    requireCapacity(changes.size());
    Set<String> ids = new HashSet<>();
    for (JsonNode order : changes) {
      String id = order.required("orderId").asString();
      UUID.fromString(id);
      if (!ids.add(id)) throw new IllegalStateException("REPLAY_DUPLICATE_ORDER");
      String state = order.required("status").asString();
      if (state.equals("OPEN") || state.equals("PARTIALLY_FILLED")) orders.put(id, order);
      else if (state.equals("FILLED") || state.equals("CANCELED")) orders.remove(id);
      else throw new IllegalStateException("REPLAY_STATUS_INVALID");
      requireCapacity(orders.size());
    }
  }

  private static void requireCapacity(int size) {
    if (size > LIMIT) throw new IllegalStateException("REPLAY_LIMIT_EXCEEDED");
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
