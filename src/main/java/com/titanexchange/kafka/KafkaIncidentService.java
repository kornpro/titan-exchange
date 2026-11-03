package com.titanexchange.kafka;

import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class KafkaIncidentService {
  private final KafkaIncidentMapper mapper;
  private final boolean enabled;
  private final TransactionTemplate transaction;

  public KafkaIncidentService(
      KafkaIncidentMapper mapper,
      PlatformTransactionManager manager,
      @Value("${titan.kafka.external-alerts-enabled:false}") boolean enabled) {
    this.mapper = mapper;
    this.enabled = enabled;
    transaction = new TransactionTemplate(manager);
    transaction.setTimeout(3);
  }

  public void observe(String state, Instant observedAt) {
    if (!enabled) return;
    transaction.executeWithoutResult(status -> store(state, observedAt));
  }

  private void store(String state, Instant at) {
    var checkpoint = mapper.lock();
    if (checkpoint == null) throw new IllegalStateException("KAFKA_HEALTH_CHECKPOINT_MISSING");
    if (checkpoint.lastObservedAt() != null && !at.isAfter(checkpoint.lastObservedAt())) return;
    boolean recovered = "BACKLOG_BELOW_LIMIT/WITHIN_THRESHOLD".equals(state);
    UUID incident = checkpoint.incidentId();
    if (incident == null && !recovered) {
      incident = UUID.randomUUID();
      mapper.open(incident, state, at);
      mapper.enqueue("KAFKA_HEALTH_ATTENTION", incident);
    } else if (incident != null) {
      mapper.update(incident, state, at, recovered);
      if (recovered) mapper.enqueue("KAFKA_HEALTH_RECOVERED", incident);
    }
    mapper.advance(recovered ? null : incident, at);
  }
}
