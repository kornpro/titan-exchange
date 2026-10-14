package com.titanexchange.reconciliation;

import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface BalanceOverviewMapper {
  Instant now();

  BalanceOverview.Row running();

  BalanceOverview.Row completed();
}
