package com.titanexchange.admin;

import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/** 여러 운영자가 동시에 눌러도 앱당 30초에 한 번만 읽습니다. 실패도 잠시 보관합니다. */
@Service
public class CapacityInventory {
  public record Snapshot(
      Instant observedAt,
      String status,
      List<CapacityMapper.TableSize> tables,
      List<CapacityMapper.Partition> partitions) {}

  private final CapacityMapper mapper;
  private Snapshot cached;
  private long expires;

  public CapacityInventory(CapacityMapper mapper) {
    this.mapper = mapper;
  }

  public synchronized Snapshot read() {
    if (cached != null && System.nanoTime() - expires < 0) return cached;
    try {
      cached =
          new Snapshot(
              Instant.now(),
              "AVAILABLE",
              List.copyOf(mapper.tables()),
              List.copyOf(mapper.partitions()));
    } catch (org.springframework.dao.DataAccessException error) {
      cached = new Snapshot(Instant.now(), "UNAVAILABLE", List.of(), List.of());
    }
    expires = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
    return cached;
  }
}
