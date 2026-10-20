package com.titanexchange.reconciliation;

import com.titanexchange.logging.*;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TransferResultNoteService {
  public static class Conflict extends RuntimeException {}

  public static class MissingResult extends RuntimeException {}

  private final TransferResultNoteMapper mapper;
  private final TransactionTemplate transaction;

  public TransferResultNoteService(
      TransferResultNoteMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  public TransferResultNote add(
      UUID adminId, UUID requestId, UUID batchId, UUID transferId, String kind, String memo) {
    if (adminId == null
        || requestId == null
        || batchId == null
        || transferId == null
        || !("ACKNOWLEDGED".equals(kind) || "ACTION_NOTE".equals(kind))
        || memo == null
        || memo.isBlank()
        || memo.length() > 2000
        || memo.indexOf(0) >= 0)
      throw new IllegalArgumentException("대상·기록 구분과 1~2000자의 메모를 확인하세요.");
    var parent = MdcScope.current();
    var trace = parent == null ? TraceContext.root() : parent.child();
    var candidate =
        new TransferResultNote(
            0,
            adminId.toString(),
            requestId.toString(),
            batchId.toString(),
            transferId.toString(),
            kind,
            memo.strip(),
            null,
            trace.rootUuid(),
            trace.uuid());
    try (var ignored = MdcScope.open(trace)) {
      var saved = transaction.execute(status -> save(candidate));
      LoggerFactory.getLogger(getClass())
          .info(
              "TRANSFER_RESULT_NOTE_SAVED note_id={} batch_id={} transfer_id={}",
              saved.id(),
              saved.batchId(),
              saved.transferId());
      return saved;
    }
  }

  private TransferResultNote save(TransferResultNote candidate) {
    if (!mapper.canWrite(candidate.adminId()))
      throw new AccessDeniedException("RECONCILIATION_NOTE_FORBIDDEN");
    var existing = mapper.request(candidate.adminId(), candidate.requestId());
    if (existing != null) return sameRequest(existing, candidate);
    // 항목별로 기록 순서를 직렬화합니다. 점검 금액이나 결과는 수정하지 않습니다.
    if (!Boolean.TRUE.equals(mapper.lockResult(candidate.batchId(), candidate.transferId())))
      throw new MissingResult();
    mapper.insert(candidate);
    return sameRequest(mapper.request(candidate.adminId(), candidate.requestId()), candidate);
  }

  private TransferResultNote sameRequest(TransferResultNote saved, TransferResultNote candidate) {
    if (!saved.batchId().equals(candidate.batchId())
        || !saved.transferId().equals(candidate.transferId())
        || !saved.kind().equals(candidate.kind())
        || !saved.memo().equals(candidate.memo())) throw new Conflict();
    return saved;
  }
}
