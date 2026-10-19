package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TransferCheckService {
  private final TransferCheckMapper mapper;
  private final OrderCheckMapper reservations;
  private final TransactionTemplate snapshot;
  private final String clearingAccount;
  private final String feeAccount;

  public TransferCheckService(
      TransferCheckMapper mapper,
      OrderCheckMapper reservations,
      PlatformTransactionManager manager,
      @Value("${titan.transfers.clearing-account-id:}") String clearingAccount,
      @Value("${titan.trading.fee-account-id:}") String feeAccount) {
    this.mapper = mapper;
    this.reservations = reservations;
    this.clearingAccount = accountId(clearingAccount);
    this.feeAccount = accountId(feeAccount);
    snapshot = new TransactionTemplate(manager);
    snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    snapshot.setReadOnly(true);
    snapshot.setTimeout(10);
  }

  public TransferCheck check(String kind, UUID id) {
    if (!Set.of("DEPOSIT", "WITHDRAWAL").contains(kind) || id == null) {
      throw new IllegalArgumentException("입출금 구분과 UUID가 필요합니다.");
    }
    return snapshot.execute(status -> compare(kind, id));
  }

  private TransferCheck compare(String kind, UUID id) {
    var target = mapper.find(id, kind);
    if (target == null) return null;
    var differences = mapper.differences(id, kind, clearingAccount, feeAccount);
    var items = new ArrayList<OrderCheck.Item>();
    items.add(
        OrderCheck.Item.amount(
            "누락·추가된 원장 묶음 수",
            BigDecimal.ZERO,
            BigDecimal.valueOf(differences.operationDifferences())));
    items.add(
        OrderCheck.Item.amount(
            "계정·자산·구분·금액이 다른 원장 항목 수",
            BigDecimal.ZERO,
            BigDecimal.valueOf(differences.entryDifferences())));
    if (kind.equals("WITHDRAWAL")) {
      boolean completed =
          Set.of("CONFIRMED", "CANCELED", "REJECTED", "FAILED").contains(target.status());
      BigDecimal expected = completed ? BigDecimal.ZERO : target.amount().add(target.fee());
      items.add(OrderCheck.Item.amount("출금 예약 금액", expected, target.reservedAmount()));
      BigDecimal balance = reservations.reservedBalance(target.accountId(), target.asset());
      // 잔고 행 자체가 없는 경우를 예약 금액 0인 정상 잔고와 구분합니다.
      items.add(OrderCheck.Item.text("계정 잔고 존재", "있음", balance == null ? "없음" : "있음"));
      if (balance != null) {
        items.add(
            OrderCheck.Item.amount(
                "계정 예약 잔고 (같은 자산의 주문과 출금)",
                reservations.reservedFunds(target.accountId(), target.asset()),
                balance));
      }
    }
    var result =
        new TransferCheck(
            target.id(),
            kind,
            target.status(),
            target.rootUuid(),
            target.checkedAt(),
            List.copyOf(items));
    LoggerFactory.getLogger(TransferCheckService.class)
        .info(
            "TRANSFER_RECONCILIATION_FINISHED transfer_id={} kind={} passed={}",
            id,
            kind,
            result.passed());
    return result;
  }

  private static String accountId(String value) {
    return value.isBlank() ? null : UUID.fromString(value).toString();
  }
}
