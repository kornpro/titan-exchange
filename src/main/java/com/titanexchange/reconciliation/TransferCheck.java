package com.titanexchange.reconciliation;

import java.time.Instant;
import java.util.List;

/** 입출금 한 건의 상태와 내부 원장을 같은 스냅샷에서 비교한 결과입니다. */
public record TransferCheck(
    String id,
    String kind,
    String status,
    String rootUuid,
    Instant checkedAt,
    List<OrderCheck.Item> items) {
  public boolean passed() {
    for (var item : items) {
      if (!item.passed()) return false;
    }
    return true;
  }
}
