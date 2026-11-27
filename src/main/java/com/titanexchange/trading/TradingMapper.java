package com.titanexchange.trading;

import com.titanexchange.matching.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TradingMapper {
  TradingRows.EngineState lockEngine();

  List<String> findMarketIds();

  List<TradingRows.ActiveOrder> findActiveOrdersByIds(@Param("ids") List<UUID> ids);

  boolean hasReservationMismatch();

  TradingRows.CancelTarget findCancelTarget(
      @Param("orderId") UUID orderId, @Param("accountId") UUID accountId);

  // 모든 확정 명령은 이 경계를 통과합니다. 기록 실패 시 금융 변경도 함께 롤백됩니다.
  default int advanceEngine(long sequence) {
    appendReplayJournal(sequence);
    appendFinancialJournal(sequence);
    return updateEngineSequence(sequence);
  }

  int appendFinancialJournal(@Param("sequence") long sequence);

  int appendReplayJournal(@Param("sequence") long sequence);

  int updateEngineSequence(@Param("sequence") long sequence);

  TradingRows.Customer findCustomer(@Param("actorId") UUID actorId);

  TradingRows.SavedCommand findCommand(
      @Param("actorId") UUID actorId, @Param("requestId") String requestId);

  TradingRows.Market findMarket(@Param("marketId") UUID marketId);

  List<TradingRows.ActiveOrder> findActiveOrders(@Param("marketId") UUID marketId);

  boolean isFeeAccount(@Param("accountId") UUID accountId);

  BigDecimal available(@Param("accountId") UUID accountId, @Param("asset") String asset);

  int insertCommand(
      @Param("command") TradingRows.Command command,
      @Param("code") String code,
      @Param("succeeded") boolean succeeded);

  int insertResult(@Param("commandId") UUID commandId, @Param("body") String body);

  int insertOrder(
      @Param("command") TradingRows.Command command,
      @Param("order") LimitOrder order,
      @Param("asset") String asset,
      @Param("reserved") BigDecimal reserved);

  int updateOrder(
      @Param("command") TradingRows.Command command,
      @Param("result") MatchPlan.OrderResult result,
      @Param("reserved") BigDecimal reserved);

  int insertTrade(
      @Param("command") TradingRows.Command command,
      @Param("marketId") UUID marketId,
      @Param("tradeId") UUID tradeId,
      @Param("trade") MatchPlan.Trade trade);

  int insertAccountTrades(
      @Param("command") TradingRows.Command command,
      @Param("tradeId") UUID tradeId,
      @Param("buyer") UUID buyer,
      @Param("seller") UUID seller);

  int insertHistoryDelivery(@Param("command") TradingRows.Command command, @Param("tradeId") UUID tradeId);

  boolean hasCommandReference(@Param("command") TradingRows.Command command);

  boolean hasLedgerReference(@Param("accountId") UUID accountId, @Param("asset") String asset);

  int ensureBalance(@Param("accountId") UUID accountId, @Param("asset") String asset);

  int moveBalance(
      @Param("accountId") UUID accountId,
      @Param("asset") String asset,
      @Param("available") BigDecimal available,
      @Param("reserved") BigDecimal reserved,
      @Param("command") TradingRows.Command command);

  int insertLedgerTransaction(
      @Param("command") TradingRows.Command command,
      @Param("id") UUID id,
      @Param("index") int index,
      @Param("type") String type,
      @Param("orderId") UUID orderId,
      @Param("tradeId") UUID tradeId);

  int insertLedgerEntry(
      @Param("command") TradingRows.Command command,
      @Param("id") UUID id,
      @Param("transactionId") UUID transactionId,
      @Param("index") int index,
      @Param("entry") LedgerWriter.Entry entry);

  int insertEvent(
      @Param("command") TradingRows.Command command,
      @Param("id") UUID id,
      @Param("body") String body);

  int insertOutbox(
      @Param("command") TradingRows.Command command,
      @Param("id") UUID id,
      @Param("eventId") UUID eventId);

  @org.apache.ibatis.annotations.Insert(
      "INSERT INTO exchange.kafka_order_deliveries(outbox_id, command_sequence)"
          + " VALUES(#{id},#{sequence})")
  int insertKafkaDelivery(@Param("id") UUID id, @Param("sequence") long sequence);

  int insertOutboxPayload(@Param("id") UUID id, @Param("body") String body);
}
