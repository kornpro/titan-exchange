package com.titanexchange.api;

import com.titanexchange.matching.OrderStatus;
import com.titanexchange.matching.Side;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class CustomerHistoryService {
  private final com.titanexchange.history.TradeHistoryReads reads;

  public CustomerHistoryService(com.titanexchange.history.TradeHistoryReads reads) {
    this.reads = reads;
  }

  public HistoryPage<OrderDetail> orders(
      UUID actor,
      Instant from,
      Instant to,
      String market,
      Side side,
      OrderStatus status,
      int size,
      String cursor) {
    // 1. 검색 조건과 커서를 검사합니다.
    HistorySearch search =
        HistorySearch.create(actor, "orders", from, to, market, side, status, size, cursor);
    // 2. 전체 COUNT 없이 한 행 더 읽습니다.
    List<OrderDetail> rows = reads.orders(search);
    boolean hasNext = rows.size() > size;
    List<OrderDetail> items = rows.subList(0, Math.min(size, rows.size()));
    // 3. 실제 반환한 마지막 행을 다음 페이지의 시작 위치로 사용합니다.
    String next = null;
    if (hasNext) {
      OrderDetail last = items.getLast();
      next = HistoryCursor.encode(search.searchKey(), last.createdAt(), last.orderId());
    }
    return new HistoryPage<>(items, next, hasNext);
  }

  public HistoryPage<TradeDetail> trades(
      UUID actor, Instant from, Instant to, String market, Side side, int size, String cursor) {
    HistorySearch search =
        HistorySearch.create(actor, "trades", from, to, market, side, null, size, cursor);
    List<TradeDetail> rows = reads.trades(search);
    boolean hasNext = rows.size() > size;
    List<TradeDetail> items = rows.subList(0, Math.min(size, rows.size()));
    String next = null;
    if (hasNext) {
      TradeDetail last = items.getLast();
      next = HistoryCursor.encode(search.searchKey(), last.recordedAt(), last.tradeId());
    }
    return new HistoryPage<>(items, next, hasNext);
  }
}
