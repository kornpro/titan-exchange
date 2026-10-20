package com.titanexchange.reconciliation;

import java.time.Instant;

public record TransferResultNote(
    long id,
    String adminId,
    String requestId,
    String batchId,
    String transferId,
    String kind,
    String memo,
    Instant createdAt,
    String rootUuid,
    String uuid) {
  public String kindText() {
    return kind.equals("ACKNOWLEDGED") ? "확인 기록" : "조치 메모";
  }
}
