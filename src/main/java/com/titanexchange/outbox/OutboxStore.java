package com.titanexchange.outbox;

import com.titanexchange.logging.TraceContext;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OutboxStore {
  public record Claim(OutboxJob job, String owner, int attempt, TraceContext trace) {}

  private final OutboxMapper mapper;
  private final TransactionTemplate transaction;

  public OutboxStore(OutboxMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  public Claim claim() {
    return transaction.execute(
        status -> {
          OutboxJob job = mapper.findReady();
          if (job == null) return null;
          String owner = UUID.randomUUID().toString();
          TraceContext trace =
              TraceContext.childOf(
                  UUID.fromString(job.rootUuid()), UUID.fromString(job.parentUuid()));
          requireOne(mapper.claim(job.id(), owner));
          requireOne(mapper.insertAttempt(job, trace.uuid()));
          return new Claim(job, owner, job.attemptCount() + 1, trace);
        });
  }

  public boolean finish(Claim claim, DeliveryResult result) {
    return transaction.execute(
        status -> {
          String next;
          if (result.outcome().equals("SUCCEEDED")) {
            next = "SUCCEEDED";
          } else if (result.retry() && claim.attempt() < claim.job().maxAttempts()) {
            next = "RETRY_WAIT";
          } else {
            next = "FAILED";
          }
          // 먼저 작업 소유권을 확인합니다. 이전 작업자는 시도 기록도 변경할 수 없습니다.
          int changed =
              mapper.finishJob(
                  claim.job().id(), claim.owner(), claim.attempt(), next, delay(claim.attempt()));
          if (changed == 0) return false;
          requireOne(mapper.finishAttempt(claim.job().id(), claim.attempt(), result));
          return true;
        });
  }

  public boolean recoverOneExpired() {
    return transaction.execute(
        status -> {
          OutboxJob job = mapper.findExpired();
          if (job == null) return false;
          // DB에 성공을 남기기 전에 프로세스가 죽었을 수 있으므로 실패로 단정하지 않습니다.
          requireOne(
              mapper.finishAttempt(
                  job.id(),
                  job.attemptCount(),
                  new DeliveryResult("UNKNOWN", true, null, "LEASE_EXPIRED")));
          String next = job.attemptCount() < job.maxAttempts() ? "RETRY_WAIT" : "FAILED";
          requireOne(mapper.expireJob(job.id(), next, delay(job.attemptCount())));
          return true;
        });
  }

  private static int delay(int attempt) {
    int seconds = 5;
    for (int previous = 1; previous < attempt && seconds < 300; previous++) {
      seconds = Math.min(300, seconds * 2);
    }
    return seconds;
  }

  private static void requireOne(int rows) {
    if (rows != 1) throw new IllegalStateException("Outbox 상태 변경 실패");
  }
}
