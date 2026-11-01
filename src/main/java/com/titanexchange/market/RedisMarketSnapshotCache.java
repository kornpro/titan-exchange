package com.titanexchange.market;

import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** 캐시 조회 → 제한된 DB 재조회 → 최신 순번만 게시합니다. 기다리는 요청 줄을 만들지 않습니다. */
@Service
@ConditionalOnProperty(name = "titan.market.redis-enabled", havingValue = "true")
public class RedisMarketSnapshotCache {
  private static final Logger log = LoggerFactory.getLogger(RedisMarketSnapshotCache.class);
  private final MarketSnapshotService source;
  private final RedisMarketSnapshotStore store;
  private final Semaphore readers = new Semaphore(16);
  private final Semaphore databaseReaders = new Semaphore(2);
  private long windowStarted = System.nanoTime();
  private int databaseStarts;
  private volatile long retryAfter;

  public RedisMarketSnapshotCache(MarketSnapshotService source, RedisMarketSnapshotStore store) {
    this.source = source;
    this.store = store;
  }

  public MarketSnapshotService.Snapshot read(String symbol) {
    if (!symbol.matches("[A-Z0-9]{2,20}-[A-Z0-9]{2,20}"))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    if (!readers.tryAcquire()) throw unavailable();
    try {
      var cached = readShared(symbol);
      if (cached != null) return cached;
      if (!databaseReaders.tryAcquire()) throw unavailable();
      try {
        if (!allowDatabaseStart()) throw unavailable();
        var snapshot = source.read(symbol);
        if (!RedisMarketSnapshotStore.fresh(snapshot)) throw unavailable();
        if (redisAvailable()) {
          try {
            if (!store.save(snapshot)) {
              // 다른 서버가 더 새 결과를 먼저 게시했다면 그 결과를 사용합니다.
              var newer = store.read(symbol);
              if (newer == null) throw unavailable();
              return newer;
            }
          } catch (org.springframework.dao.DataAccessException error) {
            pauseRedis();
          }
        }
        if (!RedisMarketSnapshotStore.fresh(snapshot)) throw unavailable();
        return snapshot;
      } finally {
        databaseReaders.release();
      }
    } finally {
      readers.release();
    }
  }

  private MarketSnapshotService.Snapshot readShared(String symbol) {
    if (!redisAvailable()) return null;
    try {
      return store.read(symbol);
    } catch (org.springframework.dao.DataAccessException
        | tools.jackson.core.JacksonException error) {
      pauseRedis();
      return null;
    }
  }

  private boolean redisAvailable() {
    return retryAfter == 0 || System.nanoTime() - retryAfter >= 0;
  }

  private synchronized void pauseRedis() {
    if (redisAvailable()) log.warn("MARKET_REDIS_UNAVAILABLE retry_after_ms=1000");
    retryAfter = System.nanoTime() + 1_000_000_000L;
  }

  private synchronized boolean allowDatabaseStart() {
    long now = System.nanoTime();
    if (now - windowStarted >= 1_000_000_000L) {
      windowStarted = now;
      databaseStarts = 0;
    }
    if (databaseStarts >= 20) return false;
    databaseStarts++;
    return true;
  }

  private ResponseStatusException unavailable() {
    return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "MARKET_SNAPSHOT_BUSY");
  }
}
