package com.titanexchange.market;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface MarketSnapshotMapper {
  @Select("SELECT last_command_sequence FROM exchange.engine_state WHERE id=1")
  long sequence();

  record Level(String price, String quantity) {}

  record Tick(String price, String quantity, Instant recordedAt) {}

  @Select(
      "SELECT symbol, base_asset, quote_asset, status FROM exchange.markets WHERE symbol=#{symbol}")
  MarketSummary market(String symbol);

  @Select(
      """
      SELECT limit_price::text AS price, sum(remaining_quantity)::text AS quantity
      FROM exchange.orders WHERE market_id=(SELECT id FROM exchange.markets WHERE symbol=#{symbol})
        AND side=#{side} AND status IN ('OPEN','PARTIALLY_FILLED')
      GROUP BY limit_price ORDER BY
        CASE WHEN #{side}='BUY' THEN limit_price END DESC,
        CASE WHEN #{side}='SELL' THEN limit_price END ASC LIMIT 15
      """)
  List<Level> levels(@Param("symbol") String symbol, @Param("side") String side);

  @Select(
      """
      SELECT price::text, quantity::text, recorded_at FROM exchange.trades
      WHERE market_id=(SELECT id FROM exchange.markets WHERE symbol=#{symbol})
        AND recorded_at >= #{from}
      ORDER BY recorded_at DESC,id DESC LIMIT 30
      """)
  List<Tick> trades(@Param("symbol") String symbol, @Param("from") Instant from);
}
