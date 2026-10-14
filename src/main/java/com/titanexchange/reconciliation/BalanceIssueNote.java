package com.titanexchange.reconciliation;

import java.time.Instant;

public record BalanceIssueNote(
    long id,
    String adminId,
    String requestId,
    String batchId,
    String accountId,
    String asset,
    String kind,
    String memo,
    Instant createdAt,
    String rootUuid,
    String uuid) {
  public String kindText() {
    return kind.equals("ACKNOWLEDGED") ? "확인 기록" : "조치 메모";
  }
}
