package com.titanexchange.api;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CustomerOrderMapper {
  String findActor(@Param("issuer") String issuer, @Param("subject") String subject);

  String findMarketId(@Param("symbol") String symbol);

  OrderDetail findOrder(@Param("actorId") UUID actorId, @Param("orderId") UUID orderId);

  String findResult(@Param("actorId") UUID actorId, @Param("requestId") String requestId);
}
