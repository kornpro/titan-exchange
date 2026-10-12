package com.titanexchange.admin;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AdminAuditMapper {
  boolean canCancel(@Param("adminId") UUID adminId, @Param("actorId") UUID actorId);

  String principalId(String adminId);

  String orderAccount(@Param("orderId") UUID orderId);

  String orderSnapshot(@Param("orderId") UUID orderId);

  void insert(AdminAuditRow row);

  List<AdminAuditRow> findByRoot(AdminAuditSearch search);

  String findResult(@Param("adminId") UUID adminId, @Param("requestId") String requestId);

  String findMarketResult(@Param("adminId") UUID adminId, @Param("requestId") String requestId);
}
