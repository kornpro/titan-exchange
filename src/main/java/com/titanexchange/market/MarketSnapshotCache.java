package com.titanexchange.market;

import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 공개 시세만 최대 1초 동안 공유합니다. 주문 판단과 고객 잔고에는 사용하지 않습니다. */
@Service
public class MarketSnapshotCache {
  private static final long CACHE_NANOS = 1_000_000_000L;
  private final MarketSnapshotService source;
  private RedisMarketSnapshotCache shared;
  private final LongSupplier nanoTime;
  private final Slot[] slots = new Slot[128];

  @Autowired
  public MarketSnapshotCache(
      MarketSnapshotService source,
      org.springframework.beans.factory.ObjectProvider<RedisMarketSnapshotCache> shared) {
    this(source, System::nanoTime);
    this.shared = shared.getIfAvailable();
  }

  MarketSnapshotCache(MarketSnapshotService source, LongSupplier nanoTime) {
    this.source = source;
    this.nanoTime = nanoTime;
    for (int i = 0; i < slots.length; i++) {
      slots[i] = new Slot();
    }
  }

  public MarketSnapshotService.Snapshot read(String symbol) {
    if (shared != null) return shared.read(symbol);
    Slot slot = slots[Math.floorMod(symbol.hashCode(), slots.length)];
    // 같은 슬롯의 첫 요청만 조회합니다. 뒤따르는 요청은 저장된 결과를 사용합니다.
    synchronized (slot) {
      if (symbol.equals(slot.symbol)
          && slot.snapshot != null
          && nanoTime.getAsLong() - slot.loadedAt < CACHE_NANOS) {
        return slot.snapshot;
      }
      // 실패하면 예전 시세를 정상 응답으로 돌려주지 않습니다.
      var snapshot = source.read(symbol);
      slot.symbol = symbol;
      slot.snapshot = snapshot;
      slot.loadedAt = nanoTime.getAsLong();
      return snapshot;
    }
  }

  private static class Slot {
    String symbol;
    MarketSnapshotService.Snapshot snapshot;
    long loadedAt;
  }
}
