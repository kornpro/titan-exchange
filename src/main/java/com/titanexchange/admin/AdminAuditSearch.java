package com.titanexchange.admin;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** [from,to) 기간과 root UUID로 좁힌 뒤 시각+ID 순서로 50건씩 읽습니다. */
public record AdminAuditSearch(
    UUID rootUuid, Instant from, Instant to, Instant afterTime, UUID afterId) {
  public AdminAuditSearch {
    if (rootUuid == null
        || from == null
        || to == null
        || !from.isBefore(to)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
      throw new IllegalArgumentException("UUID와 최대 31일의 조회 기간이 필요합니다.");
    if (from.getNano() % 1000 != 0
        || to.getNano() % 1000 != 0
        || (afterTime != null && afterTime.getNano() % 1000 != 0))
      throw new IllegalArgumentException("시각은 마이크로초(소수 6자리)까지 사용할 수 있습니다.");
    if ((afterTime == null) != (afterId == null)
        || (afterTime != null && (afterTime.isBefore(from) || !afterTime.isBefore(to))))
      throw new IllegalArgumentException("다음 페이지 위치를 확인하세요.");
  }
}
