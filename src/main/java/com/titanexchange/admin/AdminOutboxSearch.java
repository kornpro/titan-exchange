package com.titanexchange.admin;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public record AdminOutboxSearch(Instant from, Instant to, Instant afterTime, UUID afterId) {
  public AdminOutboxSearch {
    if (from == null
        || to == null
        || !from.isBefore(to)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
      throw new IllegalArgumentException("조회 기간은 최대 31일입니다.");
    if (from.getNano() % 1000 != 0
        || to.getNano() % 1000 != 0
        || (afterTime != null && afterTime.getNano() % 1000 != 0)
        || (afterTime == null) != (afterId == null)
        || (afterTime != null && (afterTime.isBefore(from) || !afterTime.isBefore(to))))
      throw new IllegalArgumentException("조회 시각과 다음 페이지 위치를 확인하세요.");
  }
}
