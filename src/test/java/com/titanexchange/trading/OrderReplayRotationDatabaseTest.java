package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titanexchange.matching.Side;
import com.titanexchange.replay.*;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OrderReplayRotationDatabaseTest extends TradingDatabaseSupport {
  private static final UUID ADMIN = uuid(71);
  @Autowired OrderReplayService replay;
  @Autowired OrderReplayMapper replayMapper;

  @BeforeEach
  void operator() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://test','replay-operator')",
        uuid(72));
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'재생 담당자')",
        ADMIN,
        uuid(72));
    replay.initialize();
  }

  private void damagedSnapshot() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "기준점 교체");
    sql.update("UPDATE exchange.order_replay_snapshot SET checksum='damaged'");
  }

  @Test
  void restorationPreservesDamagedEvidenceAndIsRetrySafe() {
    damagedSnapshot();
    var damaged = replayMapper.snapshot();
    long ledger = count("ledger_entries");
    UUID request = UUID.randomUUID();
    var restored = replay.restoreSnapshot(ADMIN, request, 0, 1, "손상 기준점 복구");
    assertThat(restored.status()).isEqualTo("RESTORED");
    assertThat(restored.previousSequence()).isEqualTo(1);
    assertThat(restored.restoredSequence()).isEqualTo(1);
    assertThat(replay.compare().status()).isEqualTo("MATCH");
    assertThat(replay.compare().replayedCommands()).isZero();
    assertThat(
            sql.queryForObject(
                "SELECT previous_body FROM exchange.order_replay_snapshot_restorations",
                String.class))
        .isEqualTo(damaged.body());
    assertThat(
            sql.queryForObject(
                "SELECT previous_checksum FROM exchange.order_replay_snapshot_restorations",
                String.class))
        .isEqualTo("damaged");
    assertThat(count("ledger_entries")).isEqualTo(ledger);
    assertThat(count("order_replay_journal")).isEqualTo(1);
    assertThat(count("order_replay_snapshot_history")).isEqualTo(1);
    assertLedgerAndReservations();
    place(BUYER_ACTOR, "second", Side.BUY, "90", "1");
    assertThat(replay.restoreSnapshot(ADMIN, request, 0, 1, "손상 기준점 복구")).isEqualTo(restored);
    assertThatThrownBy(() -> replay.restoreSnapshot(ADMIN, request, 0, 2, "손상 기준점 복구"))
        .hasMessage("REPLAY_REQUEST_CONFLICT");
    assertThat(count("order_replay_snapshot_restorations")).isEqualTo(1);
    assertThat(replay.compare().status()).isEqualTo("MATCH");
  }

  @Test
  void restorationRejectsMismatchMissingAndDamagedSource() {
    damagedSnapshot();
    UUID request = UUID.randomUUID();
    assertThatThrownBy(() -> replay.restoreSnapshot(ADMIN, request, 99, 1, "복구"))
        .hasMessage("REPLAY_SNAPSHOT_NOT_FOUND");
    sql.update("UPDATE exchange.orders SET limit_price=101");
    assertThatThrownBy(() -> replay.restoreSnapshot(ADMIN, request, 0, 1, "복구"))
        .hasMessage("REPLAY_NOT_MATCHED");
    sql.update("UPDATE exchange.orders SET limit_price=100");
    sql.update("UPDATE exchange.order_replay_journal SET checksum='damaged'");
    assertThatThrownBy(() -> replay.restoreSnapshot(ADMIN, request, 0, 1, "복구"))
        .hasMessage("REPLAY_CHECKSUM_MISMATCH");
    assertThat(replayMapper.snapshot().checksum()).isEqualTo("damaged");
    assertThat(count("order_replay_snapshot_restorations")).isZero();
  }

  @Test
  void restorationRollsBackEvidenceWhenSnapshotWriteFails() {
    damagedSnapshot();
    sql.execute(
        "ALTER TABLE exchange.order_replay_snapshot ADD CONSTRAINT test_restore_failure"
            + " CHECK(checksum='damaged')");
    try {
      assertThatThrownBy(() -> replay.restoreSnapshot(ADMIN, UUID.randomUUID(), 0, 1, "복구"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(count("order_replay_snapshot_restorations")).isZero();
      assertThat(replayMapper.snapshot().checksum()).isEqualTo("damaged");
    } finally {
      sql.execute(
          "ALTER TABLE exchange.order_replay_snapshot DROP CONSTRAINT test_restore_failure");
    }
  }

  @Test
  void restorationRejectsOrderArrivingAfterComparison() {
    damagedSnapshot();
    var observed = spy(replayMapper);
    doAnswer(
            call -> {
              place(BUYER_ACTOR, "during-restore", Side.BUY, "90", "1");
              return replayMapper.lockSequence();
            })
        .when(observed)
        .lockSequence();
    var candidate = new OrderReplayService(observed, transactionManager);
    assertThatThrownBy(() -> candidate.restoreSnapshot(ADMIN, UUID.randomUUID(), 0, 1, "복구"))
        .hasMessage("REPLAY_STATE_CHANGED");
    assertThat(count("order_replay_snapshot_restorations")).isZero();
    assertThat(replayMapper.snapshot().checksum()).isEqualTo("damaged");
    assertThat(replay.compareArchived(0).comparedSequence()).isEqualTo(2);
  }

  @Test
  void selectedArchiveReplaysWithoutRepairingDamagedCurrentSnapshot() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "첫 교체");
    place(BUYER_ACTOR, "second", Side.BUY, "90", "1");
    replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 2, "둘째 교체");
    sql.update("UPDATE exchange.order_replay_snapshot SET checksum='damaged'");
    var damaged = replayMapper.snapshot();
    long ledgerBefore = count("ledger_entries");
    assertThatThrownBy(() -> replay.compare()).hasMessage("REPLAY_CHECKSUM_MISMATCH");
    var oldest = replay.compareArchived(0);
    assertThat(oldest.status()).isEqualTo("MATCH");
    assertThat(oldest.snapshotSequence()).isZero();
    assertThat(oldest.comparedSequence()).isEqualTo(2);
    assertThat(oldest.replayedCommands()).isEqualTo(2);
    var newer = replay.compareArchived(1);
    assertThat(newer.status()).isEqualTo("MATCH");
    assertThat(newer.snapshotSequence()).isEqualTo(1);
    assertThat(newer.replayedCommands()).isEqualTo(1);
    assertThat(replayMapper.snapshot()).isEqualTo(damaged);
    assertThat(count("ledger_entries")).isEqualTo(ledgerBefore);
    assertThat(count("order_replay_snapshot_history")).isEqualTo(2);
    assertThat(count("order_replay_journal")).isEqualTo(2);
    assertLedgerAndReservations();
    sql.update("UPDATE exchange.orders SET limit_price=101 WHERE limit_price=100");
    assertThat(replay.compareArchived(0).status()).isEqualTo("MISMATCH");
  }

  @Test
  void archivedComparisonRejectsMissingDamagedAndIncompleteRecords() {
    assertThatThrownBy(() -> replay.compareArchived(-1)).hasMessage("REPLAY_REQUEST_INVALID");
    assertThatThrownBy(() -> replay.compareArchived(0)).hasMessage("REPLAY_SNAPSHOT_NOT_FOUND");
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "교체");
    sql.update("UPDATE exchange.order_replay_snapshot_history SET checksum='damaged'");
    assertThatThrownBy(() -> replay.compareArchived(0)).hasMessage("REPLAY_CHECKSUM_MISMATCH");
    sql.update(
        "UPDATE exchange.order_replay_snapshot_history SET"
            + " checksum=encode(sha256(convert_to(body,'UTF8')),'hex')");
    sql.update("UPDATE exchange.order_replay_journal SET checksum='damaged'");
    assertThatThrownBy(() -> replay.compareArchived(0)).hasMessage("REPLAY_CHECKSUM_MISMATCH");
    sql.update("DELETE FROM exchange.order_replay_journal");
    assertThatThrownBy(() -> replay.compareArchived(0)).hasMessage("REPLAY_JOURNAL_GAP");
  }

  @Test
  void rotationPreservesHistoryJournalAndRetryResultWhileNewOrdersContinue() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    UUID request = UUID.randomUUID();
    long ledgerBefore = count("ledger_entries");
    var result = replay.replaceSnapshot(ADMIN, request, 1, "기준점 갱신");
    assertThat(result.snapshotSequence()).isEqualTo(1);
    assertThat(replay.compare().status()).isEqualTo("MATCH");
    assertThat(replay.compare().replayedCommands()).isZero();
    assertThat(count("order_replay_journal")).isEqualTo(1);
    assertThat(count("ledger_entries")).isEqualTo(ledgerBefore);
    assertThat(
            sql.queryForObject(
                "SELECT body FROM exchange.order_replay_snapshot_history", String.class))
        .isEqualTo("[]");
    place(BUYER_ACTOR, "second", Side.BUY, "90", "1");
    assertThat(replay.compare().replayedCommands()).isEqualTo(1);
    assertThat(replay.compare().status()).isEqualTo("MATCH");
    assertThat(replay.replaceSnapshot(ADMIN, request, 1, "기준점 갱신")).isEqualTo(result);
    assertThatThrownBy(() -> replay.replaceSnapshot(ADMIN, request, 1, "다른 이유"))
        .hasMessage("REPLAY_REQUEST_CONFLICT");
    assertThat(count("order_replay_snapshot_history")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void anotherInstanceCompletingSameRequestDuringPreparationReturnsSavedResult() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    UUID request = UUID.randomUUID();
    var observed = spy(replayMapper);
    doAnswer(
            call -> {
              var found = replayMapper.previousRequest(ADMIN, request);
              if (found == null) replay.replaceSnapshot(ADMIN, request, 1, "동일 요청 경합");
              return found;
            })
        .when(observed)
        .previousRequest(ADMIN, request);
    var otherInstance = new OrderReplayService(observed, transactionManager);
    var result = otherInstance.replaceSnapshot(ADMIN, request, 1, "동일 요청 경합");
    assertThat(result.snapshotSequence()).isEqualTo(1);
    assertThat(count("order_replay_snapshot_history")).isEqualTo(1);
    assertThat(replay.compare().status()).isEqualTo("MATCH");
  }

  @Test
  void mismatchAndCorruptionNeverReplaceSnapshot() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    sql.update("UPDATE exchange.orders SET limit_price=101");
    assertThatThrownBy(() -> replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "불일치 검사"))
        .hasMessage("REPLAY_NOT_MATCHED");
    sql.update("UPDATE exchange.order_replay_journal SET checksum='damaged'");
    assertThatThrownBy(() -> replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "손상 검사"))
        .hasMessage("REPLAY_CHECKSUM_MISMATCH");
    assertThat(replayMapper.snapshot().sequence()).isZero();
    assertThat(count("order_replay_snapshot_history")).isZero();
  }

  @Test
  void snapshotWriteFailureAlsoRollsBackArchivedHistory() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    sql.execute(
        "ALTER TABLE exchange.order_replay_snapshot ADD CONSTRAINT test_no_rotation"
            + " CHECK(sequence=0)");
    try {
      assertThatThrownBy(() -> replay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "저장 실패 검사"))
          .isInstanceOf(RuntimeException.class);
      assertThat(replayMapper.snapshot().sequence()).isZero();
      assertThat(count("order_replay_snapshot_history")).isZero();
      assertThat(replay.compare().status()).isEqualTo("MATCH");
    } finally {
      sql.execute("ALTER TABLE exchange.order_replay_snapshot DROP CONSTRAINT test_no_rotation");
    }
  }

  @Test
  void orderCommittedAfterVerificationRejectsStaleCandidate() {
    place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    var observed = spy(replayMapper);
    doAnswer(
            call -> {
              // 검증 트랜잭션은 끝났고 교체 잠금은 아직 잡기 전인 순간을 재현합니다.
              place(BUYER_ACTOR, "between", Side.BUY, "90", "1");
              return replayMapper.lockSequence();
            })
        .when(observed)
        .lockSequence();
    var target = new OrderReplayService(observed, transactionManager);
    assertThatThrownBy(() -> target.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "경합 검사"))
        .hasMessage("REPLAY_STATE_CHANGED");
    assertThat(replayMapper.snapshot().sequence()).isZero();
    assertThat(count("order_replay_snapshot_history")).isZero();
    assertThat(replay.compare().comparedSequence()).isEqualTo(2);
    assertThat(replay.compare().status()).isEqualTo("MATCH");
  }
}
