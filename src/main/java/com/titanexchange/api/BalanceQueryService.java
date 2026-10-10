package com.titanexchange.api;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class BalanceQueryService {
  private final BalanceMapper mapper;

  public BalanceQueryService(BalanceMapper mapper) {
    this.mapper = mapper;
  }

  public BalancePage findPage(UUID actorId, String cursor, int size) {
    if (size < 1 || size > 200) throw new IllegalArgumentException("size는 1~200이어야 합니다.");
    if (cursor != null && !cursor.matches("[A-Z0-9]{2,20}"))
      throw new IllegalArgumentException("cursor는 자산 코드여야 합니다.");
    // 한 행 더 조회해 다음 페이지 여부를 확인합니다. COUNT/OFFSET은 사용하지 않습니다.
    List<BalanceSummary> rows = mapper.findPage(actorId, cursor, size + 1);
    boolean hasNext = rows.size() > size;
    List<BalanceSummary> items = rows.subList(0, Math.min(size, rows.size()));
    String next = hasNext ? items.getLast().asset() : null;
    return new BalancePage(items, next, hasNext);
  }
}
