package com.titanexchange.replay;

import com.titanexchange.common.JsonSupport;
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
  private final TransactionTemplate replace;
  private final java.util.concurrent.Semaphore comparisonSlot =
      new java.util.concurrent.Semaphore(1);
  private final JsonMapper json = JsonSupport.mapper();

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
    replace = new TransactionTemplate(manager);
    replace.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    replace.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    replace.setTimeout(5);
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
      return read.execute(status -> inspectSnapshot().comparison());
    } finally {
      comparisonSlot.release();
    }
  }

  /** 지정한 과거 기준점만 사용합니다. 현재 기준점이 손상돼도 덮어쓰지 않습니다. */
  public Comparison compareArchived(long sequence) {
    if (sequence < 0) throw new IllegalArgumentException("REPLAY_REQUEST_INVALID");
    if (!comparisonSlot.tryAcquire()) throw new IllegalStateException("REPLAY_COMPARISON_BUSY");
    try {
      return read.execute(
          status -> {
            long through = mapper.sequence();
            var snapshot = mapper.archivedSnapshot(sequence);
            if (snapshot == null) throw new IllegalStateException("REPLAY_SNAPSHOT_NOT_FOUND");
            return inspectSnapshot(snapshot, through).comparison();
          });
    } finally {
      comparisonSlot.release();
    }
  }

  private record Inspection(Comparison comparison, OrderReplayMapper.Entry original, String body) {}

  private Inspection inspectSnapshot() {
    long through = mapper.sequence();
    var snapshot = mapper.snapshot();
    if (snapshot == null)
      return new Inspection(new Comparison("NOT_INITIALIZED", 0, through, 0, 0, 0, 0), null, null);
    return inspectSnapshot(snapshot, through);
  }

  private Inspection inspectSnapshot(OrderReplayMapper.Entry snapshot, long through) {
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
    Comparison comparison =
        new Comparison(
            mismatches == 0 ? "MATCH" : "MISMATCH",
            snapshot.sequence(),
            through,
            commands,
            replayed.size(),
            current.size(),
            mismatches);
    return new Inspection(comparison, snapshot, "[" + String.join(",", rows) + "]");
  }

  private record Preparation(OrderReplayMapper.Rotation saved, Inspection checked) {}

  public record Replacement(String status, long previousSequence, long snapshotSequence) {}

  /** 오래 걸리는 검증은 잠금 밖에서 하고, 교체 직전에 순번과 기준점을 다시 확인합니다. */
  public Replacement replaceSnapshot(
      UUID admin, UUID request, long expectedSequence, String reason) {
    Objects.requireNonNull(admin);
    Objects.requireNonNull(request);
    if (expectedSequence < 0 || reason == null || reason.isBlank() || reason.length() > 500)
      throw new IllegalArgumentException("REPLAY_REQUEST_INVALID");
    String normalizedReason = reason.strip();
    if (!comparisonSlot.tryAcquire()) throw new IllegalStateException("REPLAY_COMPARISON_BUSY");
    try {
      // 재요청 확인과 후보 검증도 같은 DB 시점을 봅니다.
      Preparation prepared =
          read.execute(
              status -> {
                var saved = mapper.previousRequest(admin, request);
                return saved != null
                    ? new Preparation(saved, null)
                    : new Preparation(null, inspectSnapshot());
              });
      if (prepared.saved() != null)
        return savedReplacement(prepared.saved(), expectedSequence, normalizedReason);
      Inspection checked = prepared.checked();
      Comparison result = checked.comparison();
      if (!result.status().equals("MATCH")) throw new IllegalStateException("REPLAY_NOT_MATCHED");
      if (result.comparedSequence() != expectedSequence)
        throw new IllegalStateException("REPLAY_STATE_CHANGED");
      if (result.snapshotSequence() == expectedSequence)
        throw new IllegalStateException("REPLAY_NOT_ADVANCED");
      String nextChecksum = checksum(checked.body());
      return replace.execute(
          status -> {
            long latest = mapper.lockSequence();
            // 다른 앱에서 같은 요청을 먼저 완료했을 수도 있습니다.
            var completed = mapper.previousRequest(admin, request);
            if (completed != null)
              return savedReplacement(completed, expectedSequence, normalizedReason);
            if (latest != expectedSequence
                || !Objects.equals(mapper.snapshot(), checked.original()))
              throw new IllegalStateException("REPLAY_STATE_CHANGED");
            var trace = com.titanexchange.logging.MdcScope.current();
            if (trace == null) trace = com.titanexchange.logging.TraceContext.root();
            mapper.archive(
                checked.original(),
                expectedSequence,
                nextChecksum,
                admin,
                request,
                normalizedReason,
                UUID.fromString(trace.rootUuid()),
                UUID.fromString(trace.uuid()));
            if (mapper.replaceSnapshot(
                    result.snapshotSequence(), expectedSequence, checked.body(), nextChecksum)
                != 1) throw new IllegalStateException("REPLAY_STATE_CHANGED");
            return new Replacement("REPLACED", result.snapshotSequence(), expectedSequence);
          });
    } finally {
      comparisonSlot.release();
    }
  }

  public record Restored(
      String status, long sourceSequence, long previousSequence, long restoredSequence) {}

  private record RestorePreparation(
      OrderReplayMapper.Restoration saved, OrderReplayMapper.Entry current, Inspection checked) {}

  /** 보관본으로 검증한 현재 주문 상태를 새 기준점으로 저장합니다. 금융 데이터는 바꾸지 않습니다. */
  public Restored restoreSnapshot(
      UUID admin, UUID request, long sourceSequence, long expectedSequence, String reason) {
    Objects.requireNonNull(admin);
    Objects.requireNonNull(request);
    if (sourceSequence < 0
        || expectedSequence < 0
        || reason == null
        || reason.isBlank()
        || reason.length() > 500) throw new IllegalArgumentException("REPLAY_REQUEST_INVALID");
    String normalizedReason = reason.strip();
    if (!comparisonSlot.tryAcquire()) throw new IllegalStateException("REPLAY_COMPARISON_BUSY");
    try {
      RestorePreparation prepared =
          read.execute(
              status -> {
                var saved = mapper.previousRestoration(admin, request);
                if (saved != null) return new RestorePreparation(saved, null, null);
                long through = mapper.sequence();
                var current = mapper.snapshot();
                if (current == null) throw new IllegalStateException("REPLAY_NOT_INITIALIZED");
                var source = mapper.archivedSnapshot(sourceSequence);
                if (source == null) throw new IllegalStateException("REPLAY_SNAPSHOT_NOT_FOUND");
                return new RestorePreparation(null, current, inspectSnapshot(source, through));
              });
      if (prepared.saved() != null)
        return savedRestoration(
            prepared.saved(), sourceSequence, expectedSequence, normalizedReason);
      Inspection checked = prepared.checked();
      if (!checked.comparison().status().equals("MATCH"))
        throw new IllegalStateException("REPLAY_NOT_MATCHED");
      if (checked.comparison().comparedSequence() != expectedSequence)
        throw new IllegalStateException("REPLAY_STATE_CHANGED");
      String nextChecksum = checksum(checked.body());
      return replace.execute(
          status -> {
            long latest = mapper.lockSequence();
            var saved = mapper.previousRestoration(admin, request);
            if (saved != null)
              return savedRestoration(saved, sourceSequence, expectedSequence, normalizedReason);
            if (latest != expectedSequence
                || !Objects.equals(mapper.snapshot(), prepared.current())
                || !Objects.equals(mapper.archivedSnapshot(sourceSequence), checked.original()))
              throw new IllegalStateException("REPLAY_STATE_CHANGED");
            var trace = com.titanexchange.logging.MdcScope.current();
            if (trace == null) trace = com.titanexchange.logging.TraceContext.root();
            mapper.recordRestoration(
                admin,
                request,
                sourceSequence,
                prepared.current(),
                expectedSequence,
                nextChecksum,
                normalizedReason,
                UUID.fromString(trace.rootUuid()),
                UUID.fromString(trace.uuid()));
            if (mapper.replaceSnapshot(
                    prepared.current().sequence(), expectedSequence, checked.body(), nextChecksum)
                != 1) throw new IllegalStateException("REPLAY_STATE_CHANGED");
            return new Restored(
                "RESTORED", sourceSequence, prepared.current().sequence(), expectedSequence);
          });
    } finally {
      comparisonSlot.release();
    }
  }

  private Restored savedRestoration(
      OrderReplayMapper.Restoration saved, long source, long expected, String reason) {
    if (saved.sourceSequence() != source
        || saved.restoredSequence() != expected
        || !saved.reason().equals(reason))
      throw new IllegalStateException("REPLAY_REQUEST_CONFLICT");
    return new Restored("RESTORED", source, saved.previousSequence(), expected);
  }

  public List<OrderReplayMapper.RestorationHistory> restorations() {
    return read.execute(status -> mapper.restorations());
  }

  private Replacement savedReplacement(
      OrderReplayMapper.Rotation saved, long expected, String reason) {
    if (saved.nextSequence() != expected || !saved.reason().equals(reason))
      throw new IllegalStateException("REPLAY_REQUEST_CONFLICT");
    return new Replacement("REPLACED", saved.sequence(), saved.nextSequence());
  }

  public List<OrderReplayMapper.History> history() {
    return read.execute(status -> mapper.history());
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
