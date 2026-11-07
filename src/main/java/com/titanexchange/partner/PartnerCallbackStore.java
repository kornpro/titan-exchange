package com.titanexchange.partner;

import com.titanexchange.logging.TraceContext;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PartnerCallbackStore {
  public record Claim(PartnerMapper.Callback job, UUID owner, TraceContext trace) {}

  private final PartnerMapper mapper;
  private final TransactionTemplate transaction;

  public PartnerCallbackStore(PartnerMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  public Claim claim() {
    return transaction.execute(
        status -> {
          mapper.expireExhausted();
          var job = mapper.ready();
          if (job == null) return null;
          UUID id = UUID.fromString(job.commandId());
          mapper.abandon(id);
          UUID owner = UUID.randomUUID();
          var trace =
              TraceContext.childOf(
                  UUID.fromString(job.rootUuid()), UUID.fromString(job.parentUuid()));
          mapper.claim(id, owner);
          mapper.attempt(id, job.attempts() + 1, UUID.fromString(trace.uuid()));
          return new Claim(job, owner, trace);
        });
  }

  public boolean finish(Claim claim, Integer http) {
    boolean success = http != null && http >= 200 && http < 300;
    boolean retry = http == null || http == 408 || http == 429 || http >= 500;
    int attempt = claim.job().attempts() + 1;
    String next = success ? "SUCCEEDED" : retry && attempt < 8 ? "RETRY" : "FAILED";
    return transaction.execute(
        status -> {
          int saved =
              mapper.finish(
                  UUID.fromString(claim.job().commandId()),
                  claim.owner(),
                  next,
                  http,
                  Math.min(300, 5 << Math.min(attempt - 1, 6)));
          if (saved == 1)
            mapper.finishAttempt(
                UUID.fromString(claim.trace().uuid()),
                success ? "SUCCEEDED" : http == null ? "UNKNOWN" : "FAILED",
                http);
          return saved == 1;
        });
  }
}
