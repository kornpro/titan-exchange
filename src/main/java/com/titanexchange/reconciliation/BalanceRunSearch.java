package com.titanexchange.reconciliation;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public record BalanceRunSearch(
    UUID accountId, String asset, Instant from, Instant to, Instant afterTime, UUID afterId) {
  public BalanceRunSearch {
    if (accountId == null
        || asset == null
        || !asset.matches("[A-Z0-9]{2,20}")
        || from == null
        || to == null
        || !from.isBefore(to)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
      throw new IllegalArgumentException("계정·자산과 최대 31일의 기간이 필요합니다.");
    if (from.getNano() % 1000 != 0
        || to.getNano() % 1000 != 0
        || (afterTime != null && afterTime.getNano() % 1000 != 0)
        || (afterTime == null) != (afterId == null)
        || (afterTime != null && (afterTime.isBefore(from) || !afterTime.isBefore(to))))
      throw new IllegalArgumentException("조회 시각과 다음 페이지 위치를 확인하세요.");
  }
}
