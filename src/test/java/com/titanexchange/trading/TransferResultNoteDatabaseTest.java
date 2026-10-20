package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.reconciliation.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

class TransferResultNoteDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(92), PRINCIPAL = uuid(91), BATCH = uuid(900), TRANSFER = uuid(901);
  @Autowired TransferResultNoteService notes;
  @Autowired TransferResultNoteMapper mapper;
  @Autowired TransferBatchMapper batches;

  @BeforeEach
  void setup() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','test','notes-admin')",
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'operator')",
        ADMIN,
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
    sql.update(
        "INSERT INTO"
            + " exchange.transfer_check_batches(id,admin_id,request_id,kind,from_time,to_time,root_uuid)"
            + " VALUES(?,?,gen_random_uuid(),'DEPOSIT',CURRENT_TIMESTAMP-INTERVAL '1"
            + " day',CURRENT_TIMESTAMP,gen_random_uuid())",
        BATCH,
        ADMIN);
    result(TRANSFER, "MISMATCH");
  }

  @AfterEach
  void cleanup() {
    sql.execute("DROP TRIGGER IF EXISTS test_fail_transfer_note ON exchange.transfer_result_notes");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_transfer_note()");
  }

  void result(UUID id, String outcome) {
    var report =
        new TransferCheck(
            id.toString(),
            "DEPOSIT",
            "HELD",
            uuid(800).toString(),
            Instant.now(),
            List.of(
                new OrderCheck.Item(
                    "기록 비교", "0", outcome.equals("MATCH") ? "0" : "1", outcome.equals("MATCH"))));
    batches.save(
        new TransferBatchResult(
            BATCH.toString(),
            id.toString(),
            Instant.now(),
            outcome,
            Instant.now(),
            outcome.equals("ERROR")
                ? null
                : JsonMapper.builder().build().writeValueAsString(report),
            outcome.equals("ERROR") ? "QueryTimeoutException" : null,
            UUID.randomUUID().toString()));
  }

  TransferResultNote add(UUID request, String kind, String memo) {
    return notes.add(ADMIN, request, BATCH, TRANSFER, kind, memo);
  }

  @Test
  void savesActorTraceAndOriginalReportWithoutChangingMoney() {
    var original = mapper.result(BATCH.toString(), TRANSFER.toString());
    var trace = com.titanexchange.logging.TraceContext.root();
    TransferResultNote saved;
    try (var ignored = com.titanexchange.logging.MdcScope.open(trace)) {
      saved = add(UUID.randomUUID(), "ACKNOWLEDGED", "  원장 조사 시작  ");
    }
    assertThat(saved.memo()).isEqualTo("원장 조사 시작");
    assertThat(saved.adminId()).isEqualTo(ADMIN.toString());
    assertThat(saved.rootUuid()).isEqualTo(trace.rootUuid());
    assertThat(saved.uuid()).isNotEqualTo(trace.uuid());
    add(UUID.randomUUID(), "ACTION_NOTE", "이전 메모 정정: 수취 계정 확인 중");
    assertThat(mapper.result(BATCH.toString(), TRANSFER.toString())).isEqualTo(original);
    assertThat(mapper.history(BATCH.toString(), TRANSFER.toString(), 0)).hasSize(2);
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  @Test
  void concurrentReplayIsSavedOnceAndPayloadConflictIsRejected() throws Exception {
    UUID request = UUID.randomUUID();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var one = pool.submit(() -> add(request, "ACTION_NOTE", "조사"));
      var two = pool.submit(() -> add(request, "ACTION_NOTE", "조사"));
      assertThat(one.get(10, TimeUnit.SECONDS).id()).isEqualTo(two.get(10, TimeUnit.SECONDS).id());
    }
    assertThat(count("transfer_result_notes")).isEqualTo(1);
    assertThatThrownBy(() -> add(request, "ACTION_NOTE", "다른 내용"))
        .isInstanceOf(TransferResultNoteService.Conflict.class);
    assertThatThrownBy(() -> add(request, "ACKNOWLEDGED", "조사"))
        .isInstanceOf(TransferResultNoteService.Conflict.class);
    assertThatThrownBy(() -> notes.add(ADMIN, request, BATCH, uuid(999), "ACTION_NOTE", "조사"))
        .isInstanceOf(TransferResultNoteService.Conflict.class);
  }

  @Test
  void validatesPermissionTargetAndMemoBeforeWriting() {
    assertThatThrownBy(() -> add(UUID.randomUUID(), "RESOLVED", "조사"))
        .isInstanceOf(IllegalArgumentException.class);
    for (String memo : List.of(" ", "x".repeat(2001), "bad\0memo")) {
      assertThatThrownBy(() -> add(UUID.randomUUID(), "ACTION_NOTE", memo))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(
            () -> notes.add(ADMIN, UUID.randomUUID(), BATCH, uuid(999), "ACTION_NOTE", "조사"))
        .isInstanceOf(TransferResultNoteService.MissingResult.class);
    UUID request = UUID.randomUUID();
    add(request, "ACTION_NOTE", "조사");
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    assertThatThrownBy(() -> add(request, "ACTION_NOTE", "조사"))
        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    assertThat(count("transfer_result_notes")).isEqualTo(1);
  }

  @Test
  void pagesFiftyNotesAndKeepsDifferentTargetsSeparate() {
    for (int i = 0; i < 53; i++) add(UUID.randomUUID(), "ACTION_NOTE", "조사 " + i);
    UUID other = uuid(902);
    result(other, "ERROR");
    notes.add(ADMIN, UUID.randomUUID(), BATCH, other, "ACTION_NOTE", "검사 실패 조사");
    var first = mapper.history(BATCH.toString(), TRANSFER.toString(), 0);
    assertThat(first).hasSize(51);
    var rest = mapper.history(BATCH.toString(), TRANSFER.toString(), first.get(49).id());
    assertThat(rest).hasSize(3);
    assertThat(rest).extracting(TransferResultNote::id).doesNotContain(first.getFirst().id());
    assertThat(mapper.history(BATCH.toString(), other.toString(), 0)).hasSize(1);
  }

  @Test
  void permitsNotesOnMatchingHeldResultsAndErrorsWithoutMarkingResolved() {
    UUID match = uuid(902), error = uuid(903);
    result(match, "MATCH");
    result(error, "ERROR");
    notes.add(ADMIN, UUID.randomUUID(), BATCH, match, "ACKNOWLEDGED", "보류 사유 조사");
    notes.add(ADMIN, UUID.randomUUID(), BATCH, error, "ACTION_NOTE", "DB 연결 확인");
    assertThat(mapper.result(BATCH.toString(), match.toString()).result().status())
        .isEqualTo("HELD");
    assertThat(mapper.result(BATCH.toString(), error.toString()).outcome()).isEqualTo("ERROR");
    assertThat(batches.find(BATCH).status()).isEqualTo("QUEUED");
  }

  @Test
  void failedInsertCanBeRetriedWithSameRequest() {
    UUID request = UUID.randomUUID();
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_transfer_note() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN RAISE EXCEPTION 'intentional note storage failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_transfer_note BEFORE INSERT ON exchange.transfer_result_notes FOR"
            + " EACH ROW EXECUTE FUNCTION exchange.test_fail_transfer_note()");
    assertThatThrownBy(() -> add(request, "ACTION_NOTE", "조사"))
        .hasStackTraceContaining("intentional note storage failure");
    assertThat(count("transfer_result_notes")).isZero();
    sql.execute("DROP TRIGGER test_fail_transfer_note ON exchange.transfer_result_notes");
    var saved = add(request, "ACTION_NOTE", "조사");
    assertThat(add(request, "ACTION_NOTE", "조사").id()).isEqualTo(saved.id());
  }
}
