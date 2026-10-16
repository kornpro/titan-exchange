package com.titanexchange.api;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record WithdrawalSearch(
    UUID actorId,
    Instant from,
    Instant to,
    String status,
    String searchKey,
    HistoryCursor.Position after) {
  static WithdrawalSearch create(
      UUID actor, boolean admin, Instant from, Instant to, String status, String cursor) {
    HistorySearch.create(actor, "withdrawals", from, to, null, null, null, 50, null);
    if (status != null
        && !Set.of(
                "REQUESTED",
                "APPROVED",
                "SENDING",
                "UNKNOWN",
                "BROADCAST",
                "CONFIRMED",
                "CANCELED",
                "REJECTED",
                "FAILED")
            .contains(status)) throw new IllegalArgumentException("출금 상태를 확인하세요.");
    String key =
        HistoryCursor.searchKey(
            actor, admin ? "admin-withdrawals" : "withdrawals", from, to, null, null, status);
    return new WithdrawalSearch(
        actor, from, to, status, key, HistoryCursor.decode(cursor, key, from, to));
  }
}
