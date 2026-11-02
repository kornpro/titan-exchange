package com.titanexchange.kafka;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 구독·poll·commit 없이 소비 그룹의 책갈피와 읽을 수 있는 끝 위치만 조회합니다. */
@Service
public class KafkaConsumerProgress {
  public record Status(
      String state,
      Instant observedAt,
      Long committed,
      Long readableEnd,
      Long offsetDistance,
      long warningThreshold) {}

  private final KafkaOrderClients clients;
  private final boolean enabled;
  private final long warningThreshold;
  private Status cached;
  private long refreshAfter;

  public KafkaConsumerProgress(
      KafkaOrderClients clients,
      @Value("${titan.kafka.enabled:false}") boolean enabled,
      @Value("${titan.kafka.lag-warning-offsets:1000}") long warningThreshold) {
    if (warningThreshold < 1) throw new IllegalArgumentException("lag warning must be positive");
    this.clients = clients;
    this.enabled = enabled;
    this.warningThreshold = warningThreshold;
  }

  // 여러 운영자가 새로고침해도 앱당 5초에 한 번만 조회합니다. 실패도 잠깐 보관합니다.
  public synchronized Status read() {
    if (cached != null && System.nanoTime() < refreshAfter) return cached;
    cached = enabled ? query() : status("DISABLED", null, null, null);
    refreshAfter = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    return cached;
  }

  private Status query() {
    Consumer<String, String> consumer = null;
    long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
    try {
      consumer = clients.consumer();
      var partitions = consumer.partitionsFor(clients.topic(), remaining(deadline));
      if (partitions.size() != 1 || partitions.getFirst().partition() != 0)
        return status("UNEXPECTED_PARTITIONS", null, null, null);
      var partition = new TopicPartition(clients.topic(), 0);
      var selected = Set.of(partition);
      long beginning = consumer.beginningOffsets(selected, remaining(deadline)).get(partition);
      // 클라이언트의 read_committed 설정에 따라 아직 열린 트랜잭션은 끝 위치에서 제외합니다.
      long end = consumer.endOffsets(selected, remaining(deadline)).get(partition);
      var committed = consumer.committed(selected, remaining(deadline)).get(partition);
      if (committed == null) return status("NO_CHECKPOINT", null, end, null);
      long offset = committed.offset();
      if (offset < beginning) return status("RETENTION_GAP", offset, end, null);
      if (offset > end) return status("RECHECK_REQUIRED", offset, end, null);
      long distance = end - offset;
      return status(
          distance >= warningThreshold ? "WARNING" : "WITHIN_THRESHOLD", offset, end, distance);
    } catch (RuntimeException error) {
      return status("UNAVAILABLE", null, null, null);
    } finally {
      if (consumer != null) {
        try {
          consumer.close(Duration.ofMillis(200));
        } catch (RuntimeException ignored) {
          /* 조회 결과를 종료 실패로 덮어쓰지 않습니다. */
        }
      }
    }
  }

  private Duration remaining(long deadline) {
    long nanos = deadline - System.nanoTime();
    if (nanos <= 0) throw new IllegalStateException("KAFKA_PROGRESS_TIMEOUT");
    return Duration.ofNanos(nanos);
  }

  private Status status(String state, Long committed, Long end, Long distance) {
    return new Status(state, Instant.now(), committed, end, distance, warningThreshold);
  }
}
