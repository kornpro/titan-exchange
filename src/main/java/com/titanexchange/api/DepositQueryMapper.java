package com.titanexchange.api;

import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface DepositQueryMapper {
  List<DepositView> list(@Param("search") DepositSearch search, @Param("admin") boolean admin);

  DepositView detail(
      @Param("id") UUID id, @Param("actor") UUID actor, @Param("admin") boolean admin);
}
