package com.titanexchange.api;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record DepositSearch(
    UUID actorId,
    Instant from,
    Instant to,
    String status,
    String searchKey,
    HistoryCursor.Position after) {
  static DepositSearch create(
      UUID actor, boolean admin, Instant from, Instant to, String status, String cursor) {
    HistorySearch.create(actor, "deposits", from, to, null, null, null, 50, null);
    if (status != null
        && !Set.of("DETECTED", "HELD", "CREDITED", "REVIEW_REQUIRED").contains(status))
      throw new IllegalArgumentException("입금 상태를 확인하세요.");
    String key =
        HistoryCursor.searchKey(
            actor, admin ? "admin-deposits" : "deposits", from, to, null, null, status);
    return new DepositSearch(
        actor, from, to, status, key, HistoryCursor.decode(cursor, key, from, to));
  }
}
