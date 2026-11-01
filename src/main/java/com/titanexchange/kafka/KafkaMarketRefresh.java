package com.titanexchange.kafka;

import com.titanexchange.market.MarketSnapshotService;
import com.titanexchange.market.RedisMarketSnapshotStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** 수신 기록의 중복 여부와 관계없이 화면용 시세를 다시 게시합니다. */
@Service
public class KafkaMarketRefresh {
  private static final Logger log = LoggerFactory.getLogger(KafkaMarketRefresh.class);
  private final KafkaOrderMapper mapper;
  private final MarketSnapshotService source;
  private final ObjectProvider<RedisMarketSnapshotStore> stores;

  public KafkaMarketRefresh(
      KafkaOrderMapper mapper,
      MarketSnapshotService source,
      ObjectProvider<RedisMarketSnapshotStore> stores) {
    this.mapper = mapper;
    this.source = source;
    this.stores = stores;
  }

  public void refresh(KafkaOrderEvent event) {
    var store = stores.getIfAvailable();
    if (store == null) return; // Redis를 끈 구성은 수신 보관까지만 수행합니다.
    var orderId = event.result().orderId();
    if (orderId == null) return; // 생성되지 않은 거절 주문은 호가를 변경하지 않습니다.
    String symbol = mapper.orderMarket(orderId);
    if (symbol == null) throw new IllegalStateException("ORDER_MARKET_NOT_FOUND");

    // 이벤트의 가격을 더하고 빼지 않습니다. DB에 확정된 현재 상태를 통째로 읽습니다.
    var snapshot = source.read(symbol);
    if (snapshot.sequence() < event.commandSequence())
      throw new IllegalStateException("MARKET_SNAPSHOT_BEHIND_EVENT");
    if (!store.save(snapshot)) {
      var newer = store.read(symbol);
      if (newer == null || newer.sequence() < snapshot.sequence())
        throw new IllegalStateException("MARKET_REFRESH_NOT_CONFIRMED");
    }
    log.info(
        "KAFKA_MARKET_REFRESHED event_id={} symbol={} command_sequence={}",
        event.eventId(),
        symbol,
        event.commandSequence());
  }
}
