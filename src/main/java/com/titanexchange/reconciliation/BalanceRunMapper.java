package com.titanexchange.reconciliation;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BalanceRunMapper {
  boolean canRun(@Param("adminId") UUID adminId);

  BalanceRun find(@Param("id") UUID id);

  BalanceRun request(@Param("adminId") UUID adminId, @Param("requestId") UUID requestId);

  int insert(BalanceRun run);

  List<BalanceRun> history(BalanceRunSearch search);
}
