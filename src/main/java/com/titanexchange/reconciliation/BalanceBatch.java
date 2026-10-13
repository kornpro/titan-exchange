package com.titanexchange.reconciliation;

import java.time.Instant;

public record BalanceBatch(
    String id,
    String status,
    Instant startedAt,
    Instant completedAt,
    String upperAccount,
    String upperAsset,
    String afterAccount,
    String afterAsset,
    long checkedCount,
    long mismatchCount,
    long errorCount,
    String rootUuid) {
  public String statusText() {
    if (status.equals("RUNNING")) return "진행 중 · 전체 판정 미완료";
    if (status.equals("WITH_ERRORS")) return "종료 · 점검 실패 항목 있음";
    return mismatchCount > 0 ? "완료 · 불일치 있음" : "완료 · 점검한 잔고가 일치함";
  }
}
