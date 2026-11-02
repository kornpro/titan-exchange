package com.titanexchange.admin;

import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class AdminKafkaService {
  public record Status(
      Instant observedAt,
      AdminKafkaMapper.Progress progress,
      List<AdminKafkaMapper.Pending> pending,
      boolean morePending) {}

  private final AdminKafkaMapper mapper;

  public AdminKafkaService(AdminKafkaMapper mapper) {
    this.mapper = mapper;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 3)
  public Status read() {
    Instant now = Instant.now();
    var progress = mapper.progress();
    if (progress == null) throw new IllegalStateException("KAFKA_CHECKPOINT_MISSING");
    var rows = mapper.pending();
    return new Status(
        now, progress, List.copyOf(rows.subList(0, Math.min(20, rows.size()))), rows.size() > 20);
  }
}
