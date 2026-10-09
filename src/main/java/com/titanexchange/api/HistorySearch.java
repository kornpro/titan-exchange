package com.titanexchange.api;

import com.titanexchange.matching.OrderStatus;
import com.titanexchange.matching.Side;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** 날짜 범위는 [from, to)이며 같은 값으로 다음 페이지를 조회합니다. */
public record HistorySearch(
    UUID actorId,
    Instant from,
    Instant to,
    String market,
    Side side,
    OrderStatus status,
    int size,
    String searchKey,
    HistoryCursor.Position after) {
  static HistorySearch create(
      UUID actor,
      String resource,
      Instant from,
      Instant to,
      String market,
      Side side,
      OrderStatus status,
      int size,
      String cursor) {
    if (from == null
        || to == null
        || !from.isBefore(to)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
      throw new IllegalArgumentException("from/to는 필수이며 조회 기간은 0일 초과 31일 이하여야 합니다.");
    if (from.getNano() % 1000 != 0 || to.getNano() % 1000 != 0)
      throw new IllegalArgumentException("조회 시각은 마이크로초(소수 6자리)까지 사용할 수 있습니다.");
    if (size < 1 || size > 200) throw new IllegalArgumentException("size는 1~200이어야 합니다.");
    if (market != null && !market.matches("[A-Z0-9]{2,20}-[A-Z0-9]{2,20}"))
      throw new IllegalArgumentException("market은 거래쌍 심볼이어야 합니다.");
    String key =
        HistoryCursor.searchKey(
            actor,
            resource,
            from,
            to,
            market,
            side == null ? null : side.name(),
            status == null ? null : status.name());
    return new HistorySearch(
        actor,
        from,
        to,
        market,
        side,
        status,
        size,
        key,
        HistoryCursor.decode(cursor, key, from, to));
  }

  public int limit() {
    return size + 1;
  }
}
