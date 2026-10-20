package com.titanexchange.reconciliation;

import java.time.Instant;

public record TransferBatch(
    String id,
    String adminId,
    String requestId,
    String kind,
    Instant fromTime,
    Instant toTime,
    String status,
    Instant createdAt,
    Instant completedAt,
    Instant afterTime,
    String afterId,
    long checkedCount,
    long mismatchCount,
    long errorCount,
    String rootUuid,
    Instant lastProgressAt) {
  public String statusText() {
    return switch (status) {
      case "QUEUED" -> "대기 중";
      case "RUNNING" -> "진행 중";
      case "WITH_ERRORS" -> "종료 · 검사 실패 있음";
      default ->
          mismatchCount > 0 ? "종료 · 불일치 있음" : checkedCount == 0 ? "종료 · 대상 없음" : "종료 · 검사 항목 일치";
    };
  }
}
