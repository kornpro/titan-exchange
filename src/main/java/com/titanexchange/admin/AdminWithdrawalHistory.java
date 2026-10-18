package com.titanexchange.admin;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class AdminWithdrawalHistory {
  private final AdminWithdrawalHistoryMapper mapper;

  public AdminWithdrawalHistory(AdminWithdrawalHistoryMapper mapper) {
    this.mapper = mapper;
  }

  public record Page(List<AdminWithdrawalHistoryMapper.Attempt> items, Integer nextBefore) {}

  /** 최신 50건의 마지막 번호를 다음 페이지 기준으로 사용합니다. 전체 건수는 세지 않습니다. */
  public Page page(UUID withdrawalId, Integer before) {
    if (before != null && before < 1) throw new IllegalArgumentException("시도 번호는 1 이상이어야 합니다.");
    var rows = mapper.attempts(withdrawalId, before);
    boolean hasNext = rows.size() > 50;
    var items = List.copyOf(rows.subList(0, Math.min(50, rows.size())));
    Integer next = hasNext ? items.getLast().number() : null;
    return new Page(items, next);
  }
}
