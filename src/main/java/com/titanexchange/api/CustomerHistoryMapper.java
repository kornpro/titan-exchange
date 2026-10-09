package com.titanexchange.api;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CustomerHistoryMapper {
  List<OrderDetail> findOrders(HistorySearch search);

  List<TradeDetail> findTrades(HistorySearch search);
}
