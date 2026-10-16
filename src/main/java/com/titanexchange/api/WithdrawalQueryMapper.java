package com.titanexchange.api;

import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WithdrawalQueryMapper {
  List<WithdrawalView> list(
      @Param("search") WithdrawalSearch search, @Param("admin") boolean admin);

  WithdrawalView detail(
      @Param("id") UUID id, @Param("actor") UUID actor, @Param("admin") boolean admin);

  String result(
      @Param("actor") UUID actor,
      @Param("requestId") String requestId,
      @Param("admin") boolean admin);
}
