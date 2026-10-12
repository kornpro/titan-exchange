package com.titanexchange.admin;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AdminMapper {
  record Identity(String id, String displayName) {}

  Identity findEnabled(String issuer, String subject);

  List<String> findPermissions(String adminId);

  AdminOrder findOrder(@org.apache.ibatis.annotations.Param("orderId") UUID orderId);
}
