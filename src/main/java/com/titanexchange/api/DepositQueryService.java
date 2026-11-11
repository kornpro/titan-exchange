package com.titanexchange.api;

import com.titanexchange.common.PageSlice;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class DepositQueryService {
  private final DepositQueryMapper mapper;

  public DepositQueryService(DepositQueryMapper mapper) {
    this.mapper = mapper;
  }

  public HistoryPage<DepositView> page(
      UUID actor, boolean admin, Instant from, Instant to, String status, String cursor) {
    var search = DepositSearch.create(actor, admin, from, to, status, cursor);
    var rows = mapper.list(search, admin);
    var slice = PageSlice.of(rows, 50);
    boolean more = slice.hasNext();
    var page = slice.items();
    String next = null;
    if (more) {
      var last = page.getLast();
      next = HistoryCursor.encode(search.searchKey(), last.createdAt(), last.id());
    }
    return new HistoryPage<>(page, next, more);
  }
}
