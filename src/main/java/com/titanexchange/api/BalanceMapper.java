package com.titanexchange.api;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface BalanceMapper {
  List<BalanceSummary> findPage(
      @Param("actorId") UUID actorId, @Param("cursor") String cursor, @Param("limit") int limit);
}
