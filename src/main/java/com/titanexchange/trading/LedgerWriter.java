package com.titanexchange.trading;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** 업무 작업 하나의 자산별 증감 합계가 0인지 확인하고 원장과 잔고를 함께 기록합니다. */
@Component
public class LedgerWriter {
  public enum Bucket {
    AVAILABLE,
    RESERVED
  }

  public record Entry(UUID accountId, String asset, Bucket bucket, BigDecimal amount) {}

  private final TradingMapper mapper;

  public LedgerWriter(TradingMapper mapper) {
    this.mapper = mapper;
  }

  public void post(
      TradingRows.Command command,
      int operationIndex,
      String type,
      UUID orderId,
      UUID tradeId,
      List<Entry> entries) {
    if (!org.springframework.transaction.support.TransactionSynchronizationManager
        .isActualTransactionActive()) {
      throw new IllegalStateException("원장 기록은 반드시 DB 트랜잭션 안에서 실행해야 합니다.");
    }
    Map<String, BigDecimal> totals = new TreeMap<>();
    for (Entry entry : entries) {
      BigDecimal amount = entry.amount().stripTrailingZeros();
      if (amount.scale() > 18 || amount.precision() - amount.scale() > 20) {
        throw new IllegalArgumentException("원장 금액이 저장 범위를 초과했습니다.");
      }
      totals.merge(entry.asset(), amount, BigDecimal::add);
    }
    for (BigDecimal total : totals.values()) {
      if (total.signum() != 0) throw new IllegalStateException("자산별 원장 합계가 0이 아닙니다.");
    }
    UUID transactionId = UUID.randomUUID();
    mapper.insertLedgerTransaction(command, transactionId, operationIndex, type, orderId, tradeId);
    int entryIndex = 0;
    for (Entry entry : entries) {
      if (entry.amount().signum() == 0) continue;
      mapper.ensureBalance(entry.accountId(), entry.asset());
      BigDecimal available = entry.bucket() == Bucket.AVAILABLE ? entry.amount() : BigDecimal.ZERO;
      BigDecimal reserved = entry.bucket() == Bucket.RESERVED ? entry.amount() : BigDecimal.ZERO;
      if (mapper.moveBalance(entry.accountId(), entry.asset(), available, reserved, command) != 1) {
        throw new IllegalStateException("잔고 변경 실패: 부족한 잔고 또는 계정 설정을 확인하세요.");
      }
      mapper.insertLedgerEntry(command, UUID.randomUUID(), transactionId, ++entryIndex, entry);
    }
  }
}
