package com.titanexchange.market;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MarketMapper {
  List<MarketSummary> findPage(@Param("afterSymbol") String afterSymbol, @Param("limit") int limit);
}
