package com.titanexchange.api;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class WithdrawalQueryService {
  private final WithdrawalQueryMapper mapper;

  public WithdrawalQueryService(WithdrawalQueryMapper mapper) {
    this.mapper = mapper;
  }

  public HistoryPage<WithdrawalView> page(
      UUID actor, boolean admin, Instant from, Instant to, String status, String cursor) {
    var search = WithdrawalSearch.create(actor, admin, from, to, status, cursor);
    var rows = mapper.list(search, admin);
    boolean more = rows.size() > 50;
    var page = rows.subList(0, Math.min(50, rows.size()));
    String next = null;
    if (more) {
      var last = page.getLast();
      next = HistoryCursor.encode(search.searchKey(), last.createdAt(), last.id());
    }
    return new HistoryPage<>(page, next, more);
  }
}
