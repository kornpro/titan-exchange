package com.titanexchange.common;

import java.util.List;

/** SQL에서 size+1개를 읽은 뒤 화면에 보낼 size개와 다음 페이지 유무를 나눕니다. */
public record PageSlice<T>(List<T> items, boolean hasNext) {
  public PageSlice {
    items = List.copyOf(items);
  }

  public static <T> PageSlice<T> of(List<T> rows, int size) {
    if (size < 1) throw new IllegalArgumentException("페이지 크기는 양수여야 합니다.");
    return new PageSlice<>(rows.subList(0, Math.min(size, rows.size())), rows.size() > size);
  }
}
