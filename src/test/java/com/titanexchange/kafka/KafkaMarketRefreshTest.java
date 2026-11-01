package com.titanexchange.kafka;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titanexchange.market.*;
import com.titanexchange.trading.OrderOutcome;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class KafkaMarketRefreshTest {
  KafkaOrderMapper mapper = mock(KafkaOrderMapper.class);
  MarketSnapshotService source = mock(MarketSnapshotService.class);
  RedisMarketSnapshotStore store = mock(RedisMarketSnapshotStore.class);
  ObjectProvider<RedisMarketSnapshotStore> stores = mock(ObjectProvider.class);
  KafkaMarketRefresh refresh = new KafkaMarketRefresh(mapper, source, stores);

  KafkaOrderEvent event() {
    UUID root = UUID.randomUUID();
    var result =
        new OrderOutcome(
            UUID.randomUUID(),
            "ORDER_ACCEPTED",
            UUID.randomUUID(),
            "OPEN",
            "0",
            "0",
            "1",
            root,
            UUID.randomUUID());
    return new KafkaOrderEvent(1, UUID.randomUUID(), 10, root, UUID.randomUUID(), result);
  }

  MarketSnapshotService.Snapshot snapshot(long sequence) {
    return new MarketSnapshotService.Snapshot(
        new MarketSummary("BTC-USD", "BTC", "USD", "ACTIVE"),
        List.of(),
        List.of(),
        List.of(),
        Instant.now(),
        sequence);
  }

  void enabled() {
    when(stores.getIfAvailable()).thenReturn(store);
    when(mapper.orderMarket(any())).thenReturn("BTC-USD");
  }

  @Test
  void disabledDoesNotReadDatabase() {
    refresh.refresh(event());
    verifyNoInteractions(mapper, source, store);
  }

  @Test
  void laggingDatabaseCannotPublish() {
    enabled();
    when(source.read("BTC-USD")).thenReturn(snapshot(9));
    assertThatThrownBy(() -> refresh.refresh(event())).hasMessage("MARKET_SNAPSHOT_BEHIND_EVENT");
    verifyNoInteractions(store);
  }

  @Test
  void newerSharedSnapshotAllowsCompletionButMissingSnapshotRequiresRetry() {
    enabled();
    when(source.read("BTC-USD")).thenReturn(snapshot(10));
    when(store.save(any())).thenReturn(false);
    when(store.read("BTC-USD")).thenReturn(snapshot(11)).thenReturn(null);
    refresh.refresh(event());
    assertThatThrownBy(() -> refresh.refresh(event())).hasMessage("MARKET_REFRESH_NOT_CONFIRMED");
  }

  @Test
  void missingOrderMustNotBeSilentlySkipped() {
    enabled();
    when(mapper.orderMarket(any())).thenReturn(null);
    assertThatThrownBy(() -> refresh.refresh(event())).hasMessage("ORDER_MARKET_NOT_FOUND");
    verifyNoInteractions(source, store);
  }
}
