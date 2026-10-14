package com.titanexchange.reconciliation;

import java.time.Instant;

public record BalanceOverview(
    Instant observedAt, Row running, Row completed, int staleSeconds, boolean enabled) {
  public record Row(
      String id,
      Instant startedAt,
      Instant completedAt,
      Instant lastProgressAt,
      long checkedCount,
      long mismatchCount,
      long errorCount) {
    public Instant progressReference() {
      return lastProgressAt == null ? startedAt : lastProgressAt;
    }
  }

  public boolean stalled() {
    return running != null
        && !observedAt.isBefore(running.progressReference().plusSeconds(staleSeconds));
  }
}
