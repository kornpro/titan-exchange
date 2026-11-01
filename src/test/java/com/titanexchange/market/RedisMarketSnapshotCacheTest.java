package com.titanexchange.market;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.web.server.ResponseStatusException;

class RedisMarketSnapshotCacheTest {
  private final MarketSnapshotService source = mock(MarketSnapshotService.class);
  private final RedisMarketSnapshotStore store = mock(RedisMarketSnapshotStore.class);
  private final RedisMarketSnapshotCache cache = new RedisMarketSnapshotCache(source, store);

  static MarketSnapshotService.Snapshot snapshot(long sequence) {
    return new MarketSnapshotService.Snapshot(
        new MarketSummary("BTC-KRW", "BTC", "KRW", "OPEN"),
        List.of(),
        List.of(),
        List.of(),
        Instant.now(),
        sequence);
  }

  @Test
  void sharedHitDoesNotReadDatabase() {
    var snapshot = snapshot(10);
    when(store.read("BTC-KRW")).thenReturn(snapshot);
    assertThat(cache.read("BTC-KRW")).isSameAs(snapshot);
    verifyNoInteractions(source);
  }

  @Test
  void newerConcurrentPublicationWins() {
    var old = snapshot(10);
    var newer = snapshot(11);
    when(store.read("BTC-KRW")).thenReturn(null, newer);
    when(source.read("BTC-KRW")).thenReturn(old);
    when(store.save(old)).thenReturn(false);
    assertThat(cache.read("BTC-KRW")).isSameAs(newer);
  }

  @Test
  void outagePausesRedisAndLimitsDatabaseStarts() {
    when(store.read("BTC-KRW")).thenThrow(new RedisConnectionFailureException("offline"));
    when(source.read("BTC-KRW")).thenAnswer(call -> snapshot(10));
    for (int i = 0; i < 20; i++) cache.read("BTC-KRW");
    assertBusy(() -> cache.read("BTC-KRW"));
    verify(store, times(1)).read("BTC-KRW");
    verify(source, times(20)).read("BTC-KRW");
  }

  @Test
  void concurrentMissesDoNotCreateAnUnboundedDatabaseQueue() throws Exception {
    var entered = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    when(source.read("BTC-KRW"))
        .thenAnswer(
            call -> {
              entered.countDown();
              if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timeout");
              return snapshot(1);
            });
    when(store.save(any())).thenReturn(true);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = executor.submit(() -> cache.read("BTC-KRW"));
      var second = executor.submit(() -> cache.read("BTC-KRW"));
      try {
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        assertBusy(() -> cache.read("BTC-KRW"));
      } finally {
        release.countDown();
      }
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
    }
    verify(source, times(2)).read("BTC-KRW");
  }

  @Test
  void oldDatabaseSnapshotIsNotAdvertisedAsFresh() {
    var old =
        new MarketSnapshotService.Snapshot(
            snapshot(1).market(),
            List.of(),
            List.of(),
            List.of(),
            Instant.now().minusSeconds(2),
            1);
    when(source.read("BTC-KRW")).thenReturn(old);
    assertBusy(() -> cache.read("BTC-KRW"));
    verify(store, never()).save(any());
  }

  private void assertBusy(Runnable action) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(503));
  }
}
