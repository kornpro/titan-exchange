package com.titanexchange.replay;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 기준 잔고 + 확정 원장으로 금융 조회 상태를 재구성합니다. 원장 자체를 수정하지 않습니다. */
@Service
public class FinancialReplayService {
  private static final int LIMIT = FinancialStateReader.MAX_ROWS;
  private final FinancialStateReader reader;
  private final FinancialReplayMapper mapper;
  private final TransactionTemplate read;
  private final TransactionTemplate write;
  private final JsonMapper json = JsonSupport.mapper();
  private final Semaphore slot = new Semaphore(1);

  public FinancialReplayService(
      FinancialReplayMapper mapper,
      PlatformTransactionManager manager,
      FinancialStateReader reader) {
    this.mapper = mapper;
    this.reader = reader;
    read = new TransactionTemplate(manager);
    read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    read.setReadOnly(true);
    read.setTimeout(120);
    write = new TransactionTemplate(manager);
    write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    write.setTimeout(120);
  }

  public record Report(
      String status,
      long snapshotSequence,
      long throughSequence,
      int balanceDifferences,
      int responseDifferences,
      int orderDifferences,
      int withdrawalDifferences,
      int settlementDifferences,
      int rampDifferences,
      boolean restorable) {}

  public record Restored(
      String status, long sequence, int repairedBalances, int repairedResponses) {}

  private record Key(UUID account, String asset) {}

  private record Balance(String kind, BigDecimal available, BigDecimal reserved) {}

  private static class State {
    final Map<Key, Balance> balances = new LinkedHashMap<>();
    final Map<UUID, JsonNode> orders = new LinkedHashMap<>();
    final Map<UUID, JsonNode> withdrawals = new LinkedHashMap<>();
    final Map<UUID, JsonNode> settlements = new LinkedHashMap<>();
    final Map<UUID, JsonNode> ramps = new LinkedHashMap<>();
    final Map<UUID, JsonNode> commands = new LinkedHashMap<>();
    final Map<UUID, JsonNode> responses = new LinkedHashMap<>();
  }

  private record Inspection(Report report, State rebuilt, State current, String before) {}

  public long initialize(UUID admin, String reason) {
    requireReason(reason);
    return write.execute(
        status -> {
          long sequence = mapper.lockSequence();
          var existing = mapper.snapshot();
          if (existing != null) return existing.sequence();
          String body = reader.current();
          State current = state(body);
          requireResponses(current);
          requireReservations(current);
          mapper.initialize(sequence, body, ReplayHash.of(body), admin, reason.strip());
          return sequence;
        });
  }

  Report compareInTransaction() {
    return inspect().report();
  }

  /** 파일 안의 출발 사진에 모든 기록을 적용해 마지막 사진과 같아야만 승인합니다. */
  FinancialArchiveFiles.Recovered verifyArchive(
      FinancialArchiveFiles files, UUID id, String checksum) {
    State[] rebuilt = new State[1];
    return files.read(
        id,
        checksum,
        frame -> {
          if (frame.kind() == 'S') {
            rebuilt[0] = state(frame.body());
            requireResponses(rebuilt[0]);
            requireReservations(rebuilt[0]);
          } else if (frame.kind() == 'J') {
            JsonNode command = json.readTree(frame.body());
            if (command.required("command").required("command_sequence").asLong()
                != frame.sequence()) throw new IllegalStateException("FINANCIAL_SEQUENCE_INVALID");
            applyCommand(rebuilt[0], command);
          } else {
            State expected = state(frame.body());
            requireResponses(rebuilt[0]);
            requireReservations(rebuilt[0]);
            if (!rebuilt[0].orders.equals(expected.orders)
                || !rebuilt[0].withdrawals.equals(expected.withdrawals)
                || !rebuilt[0].settlements.equals(expected.settlements)
                || !rebuilt[0].ramps.equals(expected.ramps)
                || !rebuilt[0].commands.equals(expected.commands)
                || !rebuilt[0].responses.equals(expected.responses))
              throw new IllegalStateException("FINANCIAL_ARCHIVE_STATE_MISMATCH");
            for (Key key : keys(rebuilt[0], expected))
              if (!sameBalance(
                  balance(rebuilt[0], expected, key), balance(expected, rebuilt[0], key)))
                throw new IllegalStateException("FINANCIAL_ARCHIVE_STATE_MISMATCH");
          }
        });
  }

  private void applyCommand(State rebuilt, JsonNode stored) {
    applyOperations(rebuilt, stored.required("operations"));
    putRows(rebuilt.orders, stored.required("orders"));
    putRows(rebuilt.withdrawals, stored.required("withdrawals"));
    if (stored.has("settlements")) putRows(rebuilt.settlements, stored.required("settlements"));
    if (stored.has("ramps")) putRows(rebuilt.ramps, stored.required("ramps"));
    UUID id = id(stored.required("command"), "id");
    if (rebuilt.commands.putIfAbsent(id, stored.required("command")) != null)
      throw new IllegalStateException("FINANCIAL_DUPLICATE_COMMAND");
    JsonNode response = stored.required("response");
    if (!response.isObject()) throw new IllegalStateException("FINANCIAL_RESPONSE_MISSING");
    rebuilt.responses.put(id, response);
    limit(rebuilt.responses.size());
  }

  public Report compare() {
    acquire();
    try {
      return read.execute(status -> inspect().report());
    } finally {
      slot.release();
    }
  }

  /** 기존 거래 엔진과 동일 advisory lock을 확보한 오프라인 정비에서만 수행합니다. */
  public Restored restore(UUID admin, UUID request, long expectedSequence, String reason) {
    if (request == null || expectedSequence < 0)
      throw new IllegalArgumentException("FINANCIAL_REQUEST_INVALID");
    requireReason(reason);
    String normalizedReason = reason.strip();
    acquire();
    try {
      return write.execute(
          status -> {
            var prior = mapper.previous(admin, request);
            if (prior != null) return saved(prior, expectedSequence, normalizedReason);
            if (!mapper.acquireMaintenance())
              throw new IllegalStateException("FINANCIAL_ENGINE_RUNNING");
            long sequence = mapper.lockSequence();
            prior = mapper.previous(admin, request);
            if (prior != null) return saved(prior, expectedSequence, normalizedReason);
            if (sequence != expectedSequence)
              throw new IllegalStateException("FINANCIAL_STATE_CHANGED");
            Inspection checked = inspect();
            if (!checked.report().restorable())
              throw new IllegalStateException("FINANCIAL_SOURCE_MISMATCH");
            State rebuilt = checked.rebuilt();
            State current = checked.current();
            for (Key key : keys(rebuilt, current)) {
              Balance expected = balance(rebuilt, current, key);
              Balance actual = balance(current, rebuilt, key);
              if (!sameBalance(expected, actual))
                mapper.restoreBalance(
                    key.account(),
                    expected.kind(),
                    key.asset(),
                    expected.available(),
                    expected.reserved());
            }
            for (var result : rebuilt.responses.entrySet()) {
              if (!Objects.equals(result.getValue(), current.responses.get(result.getKey())))
                mapper.restoreResponse(result.getKey(), result.getValue().toString());
            }
            var trace = MdcScope.current();
            if (trace == null) trace = TraceContext.root();
            mapper.audit(
                admin,
                request,
                sequence,
                normalizedReason,
                checked.before(),
                checked.report().balanceDifferences(),
                checked.report().responseDifferences(),
                UUID.fromString(trace.rootUuid()),
                UUID.fromString(trace.uuid()));
            return new Restored(
                "RESTORED",
                sequence,
                checked.report().balanceDifferences(),
                checked.report().responseDifferences());
          });
    } finally {
      slot.release();
    }
  }

  public List<FinancialReplayMapper.Restoration> history() {
    return mapper.history();
  }

  private Restored saved(FinancialReplayMapper.Restoration saved, long sequence, String reason) {
    if (saved.sequence() != sequence || !saved.reason().equals(reason))
      throw new IllegalStateException("FINANCIAL_REQUEST_CONFLICT");
    return new Restored("RESTORED", sequence, saved.repairedBalances(), saved.repairedResponses());
  }

  private Inspection inspect() {
    long through = mapper.sequence();
    var snapshot = mapper.snapshot();
    if (snapshot == null) throw new IllegalStateException("FINANCIAL_NOT_INITIALIZED");
    if (snapshot.sequence() > through || through - snapshot.sequence() > LIMIT)
      throw new IllegalStateException("FINANCIAL_REPLAY_LIMIT");
    ReplayHash.verify(snapshot.body(), snapshot.checksum());
    State rebuilt = state(snapshot.body());
    requireResponses(rebuilt);
    requireReservations(rebuilt);
    long totalBytes = snapshot.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    List<FinancialReplayMapper.Snapshot> journals = List.of(), commands = List.of();
    int pageIndex = 0;
    for (long offset = 1; offset <= through - snapshot.sequence(); offset++) {
      long sequence = snapshot.sequence() + offset;
      if (pageIndex == journals.size()) {
        journals = mapper.journalPage(sequence - 1, through);
        commands = mapper.commandPage(sequence - 1, through);
        pageIndex = 0;
      }
      if (pageIndex >= journals.size() || journals.get(pageIndex).sequence() != sequence)
        throw new IllegalStateException("FINANCIAL_JOURNAL_GAP");
      if (pageIndex >= commands.size() || commands.get(pageIndex).sequence() != sequence)
        throw new IllegalStateException("FINANCIAL_COMMAND_MISSING");
      var journal = journals.get(pageIndex);
      if (journal == null) throw new IllegalStateException("FINANCIAL_JOURNAL_GAP");
      totalBytes += journal.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      if (totalBytes > 256_000_000) throw new IllegalStateException("FINANCIAL_REPLAY_LIMIT");
      ReplayHash.verify(journal.body(), journal.checksum());
      JsonNode stored = json.readTree(journal.body());
      String liveBody = commands.get(pageIndex++).body();
      if (liveBody == null) throw new IllegalStateException("FINANCIAL_COMMAND_MISSING");
      JsonNode live = json.readTree(liveBody);
      // 원장/명령이 손상됐다면 잔고를 고칠 근거도 없으므로 중단합니다.
      if (!stored.required("command").equals(live.required("command"))
          || !stored.required("operations").equals(live.required("operations")))
        throw new IllegalStateException("FINANCIAL_LEDGER_MISMATCH");
      if (Long.parseLong(stored.required("command").required("command_sequence").toString())
          != sequence) throw new IllegalStateException("FINANCIAL_SEQUENCE_INVALID");
      applyCommand(rebuilt, stored);
      if (sequence == Long.MAX_VALUE) break;
    }
    requireReservations(rebuilt);
    String before = reader.current();
    State current = state(before);
    if (!rebuilt.commands.equals(current.commands))
      throw new IllegalStateException("FINANCIAL_COMMAND_MISMATCH");
    int balanceDifferences = 0;
    for (Key key : keys(rebuilt, current))
      if (!sameBalance(balance(rebuilt, current, key), balance(current, rebuilt, key)))
        balanceDifferences++;
    int responses = differences(rebuilt.responses, current.responses);
    int orders = differences(rebuilt.orders, current.orders);
    int withdrawals = differences(rebuilt.withdrawals, current.withdrawals);
    int settlements = differences(rebuilt.settlements, current.settlements);
    int ramps = differences(rebuilt.ramps, current.ramps);
    boolean restorable = orders == 0 && withdrawals == 0 && settlements == 0 && ramps == 0;
    boolean match = restorable && balanceDifferences == 0 && responses == 0;
    return new Inspection(
        new Report(
            match ? "MATCH" : "MISMATCH",
            snapshot.sequence(),
            through,
            balanceDifferences,
            responses,
            orders,
            withdrawals,
            settlements,
            ramps,
            restorable),
        rebuilt,
        current,
        before);
  }

  private State state(String body) {
    JsonNode root = json.readTree(body);
    State result = new State();
    JsonNode balances = root.required("balances");
    limit(balances.size());
    for (JsonNode row : balances) {
      Key key = new Key(id(row, "account_id"), row.required("asset_code").asString());
      Balance value =
          new Balance(
              row.required("account_kind").asString(),
              amount(row, "available"),
              amount(row, "reserved"));
      if (result.balances.putIfAbsent(key, value) != null)
        throw new IllegalStateException("FINANCIAL_DUPLICATE_BALANCE");
      requireBalance(value);
    }
    putRows(result.orders, root.required("orders"));
    putRows(result.withdrawals, root.required("withdrawals"));
    if (root.has("settlements")) putRows(result.settlements, root.required("settlements"));
    if (root.has("ramps")) putRows(result.ramps, root.required("ramps"));
    JsonNode responses = root.required("responses");
    limit(responses.size());
    for (JsonNode row : responses) {
      UUID id = id(row.required("command"), "id");
      if (result.commands.putIfAbsent(id, row.required("command")) != null)
        throw new IllegalStateException("FINANCIAL_DUPLICATE_COMMAND");
      result.responses.put(id, row.required("response"));
    }
    return result;
  }

  private void applyOperations(State state, JsonNode operations) {
    limit(operations.size());
    for (JsonNode operation : operations) {
      Map<String, BigDecimal> totals = new HashMap<>();
      JsonNode entries = operation.required("entries");
      limit(entries.size());
      for (JsonNode entry : entries) {
        String asset = entry.required("asset_code").asString();
        BigDecimal amount = amount(entry, "amount");
        totals.merge(asset, amount, BigDecimal::add);
        Key key = new Key(id(entry, "account_id"), asset);
        Balance old = state.balances.get(key);
        if (old == null)
          old =
              new Balance(
                  Objects.requireNonNull(mapper.accountKind(key.account())),
                  BigDecimal.ZERO,
                  BigDecimal.ZERO);
        String bucket = entry.required("bucket").asString();
        Balance next;
        if (bucket.equals("AVAILABLE"))
          next = new Balance(old.kind(), old.available().add(amount), old.reserved());
        else if (bucket.equals("RESERVED"))
          next = new Balance(old.kind(), old.available(), old.reserved().add(amount));
        else throw new IllegalStateException("FINANCIAL_BUCKET_INVALID");
        requireBalance(next);
        state.balances.put(key, next);
      }
      for (BigDecimal sum : totals.values())
        if (sum.signum() != 0) throw new IllegalStateException("FINANCIAL_LEDGER_UNBALANCED");
    }
    limit(state.balances.size());
  }

  private void requireReservations(State state) {
    Map<Key, BigDecimal> reserved = new HashMap<>();
    for (JsonNode order : state.orders.values()) {
      String status = order.required("status").asString();
      if (status.equals("OPEN") || status.equals("PARTIALLY_FILLED"))
        reserved.merge(
            new Key(id(order, "account_id"), order.required("reserved_asset").asString()),
            amount(order, "reserved_amount"),
            BigDecimal::add);
    }
    for (JsonNode withdrawal : state.withdrawals.values())
      reserved.merge(
          new Key(id(withdrawal, "account_id"), withdrawal.required("asset_code").asString()),
          amount(withdrawal, "reserved_amount"),
          BigDecimal::add);
    for (JsonNode settlement : state.settlements.values())
      reserved.merge(
          new Key(id(settlement, "account_id"), settlement.required("asset_code").asString()),
          amount(settlement, "reserved_amount"),
          BigDecimal::add);
    for (JsonNode ramp : state.ramps.values()) {
      reserved.merge(
          new Key(id(ramp, "account_id"), ramp.required("input_asset").asString()),
          amount(ramp, "input_reserved"),
          BigDecimal::add);
      reserved.merge(
          new Key(id(ramp, "account_id"), ramp.required("output_asset").asString()),
          amount(ramp, "output_reserved"),
          BigDecimal::add);
      reserved.merge(
          new Key(id(ramp, "liquidity_account_id"), ramp.required("output_asset").asString()),
          amount(ramp, "liquidity_reserved"),
          BigDecimal::add);
    }
    Set<Key> keys = new HashSet<>(reserved.keySet());
    keys.addAll(state.balances.keySet());
    for (Key key : keys) {
      BigDecimal actual =
          state.balances.containsKey(key) ? state.balances.get(key).reserved() : BigDecimal.ZERO;
      if (actual.compareTo(reserved.getOrDefault(key, BigDecimal.ZERO)) != 0)
        throw new IllegalStateException("FINANCIAL_RESERVATION_MISMATCH");
    }
  }

  private void putRows(Map<UUID, JsonNode> target, JsonNode rows) {
    limit(rows.size());
    Set<UUID> seen = new HashSet<>();
    for (JsonNode row : rows) {
      UUID id = id(row, "id");
      if (!seen.add(id)) throw new IllegalStateException("FINANCIAL_DUPLICATE_ROW");
      target.put(id, row);
    }
    limit(target.size());
  }

  private void requireResponses(State state) {
    limit(state.responses.size());
    for (JsonNode response : state.responses.values())
      if (!response.isObject()) throw new IllegalStateException("FINANCIAL_RESPONSE_MISSING");
  }

  private static void requireBalance(Balance value) {
    if (value.reserved().signum() < 0
        || (!Set.of("TEST_FUNDING", "EXTERNAL_CLEARING").contains(value.kind())
            && value.available().signum() < 0)
        || (!value.kind().equals("CUSTOMER") && value.reserved().signum() != 0))
      throw new IllegalStateException("FINANCIAL_BALANCE_INVALID");
  }

  private static Set<Key> keys(State a, State b) {
    Set<Key> keys = new LinkedHashSet<>(a.balances.keySet());
    keys.addAll(b.balances.keySet());
    return keys;
  }

  private static Balance balance(State a, State fallback, Key key) {
    Balance value = a.balances.get(key);
    return value != null
        ? value
        : new Balance(fallback.balances.get(key).kind(), BigDecimal.ZERO, BigDecimal.ZERO);
  }

  private static boolean sameBalance(Balance a, Balance b) {
    return a.kind().equals(b.kind())
        && a.available().compareTo(b.available()) == 0
        && a.reserved().compareTo(b.reserved()) == 0;
  }

  private static int differences(Map<UUID, JsonNode> a, Map<UUID, JsonNode> b) {
    Set<UUID> ids = new HashSet<>(a.keySet());
    ids.addAll(b.keySet());
    int count = 0;
    for (UUID id : ids) if (!Objects.equals(a.get(id), b.get(id))) count++;
    return count;
  }

  private static BigDecimal amount(JsonNode row, String field) {
    return new BigDecimal(row.required(field).toString());
  }

  private static UUID id(JsonNode row, String field) {
    return UUID.fromString(row.required(field).asString());
  }

  private static void limit(int count) {
    if (count > LIMIT) throw new IllegalStateException("FINANCIAL_REPLAY_LIMIT");
  }

  private static void requireReason(String reason) {
    if (reason == null || reason.isBlank() || reason.length() > 500)
      throw new IllegalArgumentException("FINANCIAL_REQUEST_INVALID");
  }

  private void acquire() {
    if (!slot.tryAcquire()) throw new IllegalStateException("FINANCIAL_REPLAY_BUSY");
  }
}
