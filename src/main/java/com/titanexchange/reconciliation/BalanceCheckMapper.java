package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface BalanceCheckMapper {
  Balance balance(@Param("accountId") UUID accountId, @Param("asset") String asset);

  Totals totals(@Param("accountId") UUID accountId, @Param("asset") String asset);

  record Balance(BigDecimal available, BigDecimal reserved, Instant checkedAt) {}

  record Totals(BigDecimal available, BigDecimal reserved, long entryCount) {}
}
