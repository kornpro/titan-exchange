package com.titanexchange.market;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class MarketSnapshotCacheTest {
  private final MarketSnapshotService source = mock(MarketSnapshotService.class);
  private final AtomicLong clock = new AtomicLong();
  private final MarketSnapshotCache cache = new MarketSnapshotCache(source, clock::get);

  private MarketSnapshotService.Snapshot snapshot(String symbol) {
    return new MarketSnapshotService.Snapshot(
        new MarketSummary(symbol, "BTC", "KRW", "OPEN"),
        List.of(),
        List.of(),
        List.of(),
        Instant.parse("2026-10-28T00:00:00Z"),
        0);
  }

  @Test
  void sharesResultUntilExpiryAndPreservesObservationTime() {
    var first = snapshot("BTC-KRW");
    var second = snapshot("BTC-KRW");
    when(source.read("BTC-KRW")).thenReturn(first, second);
    assertThat(cache.read("BTC-KRW")).isSameAs(first);
    clock.set(999_999_999L);
    assertThat(cache.read("BTC-KRW")).isSameAs(first);
    verify(source, times(1)).read("BTC-KRW");
    clock.set(1_000_000_000L);
    assertThat(cache.read("BTC-KRW")).isSameAs(second);
    verify(source, times(2)).read("BTC-KRW");
  }

  @Test
  void expiredDataIsNotReturnedWhenDatabaseFailsAndRecoveryCanRetry() {
    var first = snapshot("BTC-KRW");
    when(source.read("BTC-KRW"))
        .thenReturn(first)
        .thenThrow(new IllegalStateException("database unavailable"))
        .thenReturn(first);
    cache.read("BTC-KRW");
    clock.set(1_000_000_000L);
    assertThatThrownBy(() -> cache.read("BTC-KRW")).isInstanceOf(IllegalStateException.class);
    assertThat(cache.read("BTC-KRW")).isSameAs(first);
    verify(source, times(3)).read("BTC-KRW");
  }

  @Test
  void concurrentReadersUseOneDatabaseRead() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var snapshot = snapshot("BTC-KRW");
    when(source.read("BTC-KRW"))
        .thenAnswer(
            invocation -> {
              entered.countDown();
              if (!release.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("test timed out");
              return snapshot;
            });
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = executor.submit(() -> cache.read("BTC-KRW"));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      var second = executor.submit(() -> cache.read("BTC-KRW"));
      release.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS)).isSameAs(snapshot);
      assertThat(second.get(5, TimeUnit.SECONDS)).isSameAs(snapshot);
    } finally {
      release.countDown();
    }
    verify(source, times(1)).read("BTC-KRW");
  }

  @Test
  void hashCollisionNeverReturnsAnotherMarketsData() {
    String first = "BTC-KRW";
    String collision = null;
    for (int i = 0; i < 10000; i++) {
      String candidate = "AS" + i + "-KRW";
      if (Math.floorMod(candidate.hashCode(), 128) == Math.floorMod(first.hashCode(), 128)) {
        collision = candidate;
        break;
      }
    }
    assertThat(collision).isNotNull();
    when(source.read(first)).thenReturn(snapshot(first));
    when(source.read(collision)).thenReturn(snapshot(collision));
    assertThat(cache.read(first).market().symbol()).isEqualTo(first);
    assertThat(cache.read(collision).market().symbol()).isEqualTo(collision);
    assertThat(cache.read(first).market().symbol()).isEqualTo(first);
    verify(source, times(2)).read(first);
  }
}
