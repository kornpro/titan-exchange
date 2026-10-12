package com.titanexchange.admin;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AdminMarketMapper {
  record Market(String id, String symbol, String status) {}

  Market findBySymbol(String symbol);

  boolean canChange(
      @Param("adminId") UUID adminId,
      @Param("actorId") UUID actorId,
      @Param("permission") String permission);

  String lockStatus(@Param("marketId") UUID marketId);

  int updateStatus(
      @Param("marketId") UUID marketId,
      @Param("status") String status,
      @Param("changedAt") java.time.Instant changedAt);
}
