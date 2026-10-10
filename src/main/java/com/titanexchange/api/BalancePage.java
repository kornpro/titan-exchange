package com.titanexchange.api;

import java.util.List;

public record BalancePage(List<BalanceSummary> items, String nextCursor, boolean hasNext) {
  public BalancePage {
    items = List.copyOf(items);
  }
}
