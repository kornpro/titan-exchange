package com.titanexchange.api;

import java.util.List;

public record HistoryPage<T>(List<T> items, String nextCursor, boolean hasNext) {
  public HistoryPage {
    items = List.copyOf(items);
  }
}
