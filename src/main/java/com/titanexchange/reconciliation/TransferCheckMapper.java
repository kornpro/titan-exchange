package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TransferCheckMapper {
  Target find(@Param("id") UUID id, @Param("kind") String kind);

  Differences differences(
      @Param("id") UUID id,
      @Param("kind") String kind,
      @Param("clearingAccount") String clearingAccount,
      @Param("feeAccount") String feeAccount);

  record Target(
      String id,
      String status,
      String accountId,
      String asset,
      BigDecimal amount,
      BigDecimal fee,
      BigDecimal reservedAmount,
      String rootUuid,
      Instant checkedAt) {}

  record Differences(long operationDifferences, long entryDifferences) {}
}
