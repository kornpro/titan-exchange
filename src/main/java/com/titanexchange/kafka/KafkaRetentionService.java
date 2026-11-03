package com.titanexchange.kafka;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KafkaRetentionService {
  public record Preview(Instant cutoff, int candidates, boolean dryRun) {}

  private final KafkaRetentionMapper mapper;
  private final int days;
  private final boolean dryRun;

  public KafkaRetentionService(
      KafkaRetentionMapper mapper,
      @Value("${titan.kafka.retention-days:30}") int days,
      @Value("${titan.kafka.retention-dry-run:true}") boolean dryRun) {
    if (days < 7 || days > 3650)
      throw new IllegalArgumentException("Kafka retention days must be 7..3650");
    this.mapper = mapper;
    this.days = days;
    this.dryRun = dryRun;
  }

  @Transactional(readOnly = true, timeout = 3)
  public Preview preview() {
    Instant cutoff = Instant.now().minus(days, ChronoUnit.DAYS);
    return new Preview(cutoff, mapper.preview(cutoff), dryRun);
  }

  /** 한 번에 100건까지 정리합니다. 실행 이력 저장 실패 시 삭제도 되돌립니다. */
  @Transactional(timeout = 5)
  public int runBatch() {
    Instant cutoff = Instant.now().minus(days, ChronoUnit.DAYS);
    int count = dryRun ? mapper.preview(cutoff) : mapper.deleteBatch(cutoff);
    mapper.record(UUID.randomUUID(), cutoff, dryRun, count);
    return count;
  }
}
