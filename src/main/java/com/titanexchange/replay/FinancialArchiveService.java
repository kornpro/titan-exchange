package com.titanexchange.replay;

import com.titanexchange.logging.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 파일 확정이 먼저입니다. DB 등록 전에 중단된 파일은 미등록 보관본이며 삭제 근거로 쓰지 않습니다. */
@Service
public class FinancialArchiveService {
  private final FinancialArchiveMapper archives;
  private final FinancialReplayMapper replay;
  private final FinancialReplayService financial;
  private final FinancialStateReader reader;
  private final FinancialArchiveFiles files;
  private final TransactionTemplate transaction;

  public FinancialArchiveService(
      FinancialArchiveMapper archives,
      FinancialReplayMapper replay,
      FinancialReplayService financial,
      FinancialStateReader reader,
      FinancialArchiveFiles files,
      PlatformTransactionManager manager) {
    this.archives = archives;
    this.replay = replay;
    this.financial = financial;
    this.reader = reader;
    this.files = files;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(180);
  }

  public record Result(String status, UUID archiveId, long sequence, int affected) {}

  public long sequence() {
    return replay.sequence();
  }

  public List<FinancialArchiveMapper.Archive> history() {
    return archives.archives();
  }

  public Result rotate(UUID admin, UUID request, long expected, String reason) {
    validate(request, expected, reason);
    return transaction.execute(
        status -> {
          var previous = archives.previous(admin, request, "ROTATE");
          if (previous != null) return repeated(previous, null, expected, reason);
          lock(expected);
          previous = archives.previous(admin, request, "ROTATE");
          if (previous != null) return repeated(previous, null, expected, reason);
          if (!financial.compareInTransaction().status().equals("MATCH"))
            throw new IllegalStateException("FINANCIAL_SOURCE_MISMATCH");
          var before = replay.snapshot();
          String current = reader.current();
          UUID dataset = UUID.fromString(archives.dataset());
          var stored = files.write(dataset, before, expected, current, replay::journal);
          // fsync된 파일을 다시 읽어 검사한 뒤에만 기준점을 바꿉니다.
          var verified = financial.verifyArchive(files, stored.id(), stored.checksum());
          if (!verified.dataset().equals(dataset) || verified.through() != expected)
            throw new IllegalStateException("FINANCIAL_ARCHIVE_INVALID");
          archives.insert(
              stored.id(),
              dataset,
              before.sequence(),
              expected,
              stored.checksum(),
              admin,
              request,
              reason.strip());
          archives.replace(expected, current, ReplayHash.of(current), admin, reason.strip());
          audit(admin, request, stored.id(), "ROTATE", expected, 1, reason, before);
          return new Result("COMPLETED", stored.id(), expected, 1);
        });
  }

  public Result prune(UUID admin, UUID request, UUID archive, long expected, String reason) {
    return act(admin, request, archive, expected, reason, "PRUNE", false);
  }

  public Result recoverCheckpoint(
      UUID admin, UUID request, UUID archive, long expected, String reason) {
    return act(admin, request, archive, expected, reason, "RECOVER_CHECKPOINT", true);
  }

  private Result act(
      UUID admin,
      UUID request,
      UUID archiveId,
      long expected,
      String reason,
      String action,
      boolean recover) {
    validate(request, expected, reason);
    if (archiveId == null) throw new IllegalArgumentException("FINANCIAL_REQUEST_INVALID");
    return transaction.execute(
        status -> {
          var previous = archives.previous(admin, request, action);
          if (previous != null) return repeated(previous, archiveId, expected, reason);
          lock(expected);
          previous = archives.previous(admin, request, action);
          if (previous != null) return repeated(previous, archiveId, expected, reason);
          var archive = archives.archive(archiveId);
          if (archive == null) throw new IllegalStateException("FINANCIAL_ARCHIVE_NOT_FOUND");
          var saved = financial.verifyArchive(files, archive.id(), archive.fileChecksum());
          if (!saved.dataset().toString().equals(archives.dataset())
              || !saved.dataset().equals(archive.datasetId())
              || saved.from() != archive.fromSequence()
              || saved.through() != archive.throughSequence()
              || saved.through() > expected)
            throw new IllegalStateException("FINANCIAL_ARCHIVE_INVALID");
          var before = replay.snapshot();
          int affected;
          if (recover) {
            if (before == null)
              replay.initialize(
                  saved.through(),
                  saved.checkpoint(),
                  ReplayHash.of(saved.checkpoint()),
                  admin,
                  reason.strip());
            else
              archives.replace(
                  saved.through(),
                  saved.checkpoint(),
                  ReplayHash.of(saved.checkpoint()),
                  admin,
                  reason.strip());
            // 파일 이후의 DB Journal까지 이어 검사합니다. 누락/원장 손상 시 위 교체도 롤백됩니다.
            if (!financial.compareInTransaction().restorable())
              throw new IllegalStateException("FINANCIAL_SOURCE_MISMATCH");
            affected = 1;
          } else {
            if (before == null || before.sequence() < saved.through())
              throw new IllegalStateException("FINANCIAL_ARCHIVE_NOT_COVERED");
            ReplayHash.verify(before.body(), before.checksum());
            affected = archives.prune(saved.from(), saved.through());
          }
          audit(
              admin,
              request,
              archiveId,
              action,
              expected,
              affected,
              reason,
              recover ? before : null);
          return new Result("COMPLETED", archiveId, expected, affected);
        });
  }

  private void lock(long expected) {
    if (!replay.acquireMaintenance()) throw new IllegalStateException("FINANCIAL_ENGINE_RUNNING");
    if (replay.lockSequence() != expected)
      throw new IllegalStateException("FINANCIAL_STATE_CHANGED");
  }

  private Result repeated(
      FinancialArchiveMapper.Action saved, UUID archive, long expected, String reason) {
    if ((archive != null && !saved.archiveId().equals(archive))
        || saved.expectedSequence() != expected
        || !saved.reason().equals(reason.strip()))
      throw new IllegalStateException("FINANCIAL_REQUEST_CONFLICT");
    return new Result("COMPLETED", saved.archiveId(), expected, saved.affected());
  }

  private void audit(
      UUID admin,
      UUID request,
      UUID archive,
      String action,
      long expected,
      int affected,
      String reason,
      FinancialReplayMapper.Snapshot before) {
    var trace = MdcScope.current();
    if (trace == null) trace = TraceContext.root();
    archives.audit(
        admin,
        request,
        archive,
        action,
        expected,
        affected,
        reason.strip(),
        before == null ? null : before.body(),
        before == null ? null : before.checksum(),
        UUID.fromString(trace.rootUuid()),
        UUID.fromString(trace.uuid()));
  }

  private void validate(UUID request, long expected, String reason) {
    if (request == null
        || expected < 0
        || reason == null
        || reason.isBlank()
        || reason.length() > 500) throw new IllegalArgumentException("FINANCIAL_REQUEST_INVALID");
  }
}
