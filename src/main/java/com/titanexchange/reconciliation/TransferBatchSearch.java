package com.titanexchange.reconciliation;

import java.time.*;
import java.util.UUID;

/** UTC 기간은 시작 포함·종료 제외입니다. PostgreSQL 저장 정밀도에 맞춥니다. */
public record TransferBatchSearch(Instant from, Instant to, Instant afterTime, UUID afterId) {
  public TransferBatchSearch {
    if (from == null
        || to == null
        || !from.isBefore(to)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0
        || from.getNano() % 1000 != 0
        || to.getNano() % 1000 != 0
        || (afterTime == null) != (afterId == null)
        || (afterTime != null
            && (afterTime.getNano() % 1000 != 0
                || afterTime.isBefore(from)
                || !afterTime.isBefore(to)))) {
      throw new IllegalArgumentException("최대 31일의 기간과 다음 위치를 확인하세요.");
    }
  }
}
