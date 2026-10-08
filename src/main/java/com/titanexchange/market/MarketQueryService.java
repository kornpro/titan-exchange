package com.titanexchange.market;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class MarketQueryService {
  private final MarketMapper mapper;

  public MarketQueryService(MarketMapper mapper) {
    this.mapper = mapper;
  }

  public MarketPage findPage(String afterSymbol, int size) {
    if (size < 1 || size > 200) throw new IllegalArgumentException("size는 1~200이어야 합니다.");
    if (afterSymbol != null && (afterSymbol.isBlank() || afterSymbol.length() > 45)) {
      throw new IllegalArgumentException("cursor는 1~45자의 시장 심볼이어야 합니다.");
    }
    // COUNT 없이 한 행만 더 읽어 다음 페이지 존재 여부를 판단합니다.
    List<MarketSummary> rows = mapper.findPage(afterSymbol, size + 1);
    boolean hasNext = rows.size() > size;
    List<MarketSummary> items = new ArrayList<>(rows.subList(0, Math.min(size, rows.size())));
    String nextCursor = null;
    if (hasNext) nextCursor = items.getLast().symbol();
    return new MarketPage(List.copyOf(items), nextCursor, hasNext);
  }
}
