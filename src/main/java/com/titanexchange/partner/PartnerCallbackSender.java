package com.titanexchange.partner;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.*;

public class PartnerCallbackSender {
  private final PartnerCallbackKeys keys;
  private final RestClient client;

  public PartnerCallbackSender(PartnerCallbackKeys keys, RestClient client) {
    this.keys = keys;
    this.client = client;
  }

  public Integer send(PartnerCallbackStore.Claim claim) {
    if (TransactionSynchronizationManager.isActualTransactionActive())
      throw new IllegalStateException("외부 호출 중 DB 트랜잭션을 유지할 수 없습니다.");
    var job = claim.job();
    long timestamp = Instant.now().getEpochSecond();
    try {
      return client
          .post()
          .uri(keys.endpoint(job.url()))
          .contentType(MediaType.APPLICATION_JSON)
          .header("Idempotency-Key", job.commandId())
          .header("X-Partner-Key-Id", job.keyId())
          .header("X-Partner-Timestamp", Long.toString(timestamp))
          .header(
              "X-Partner-Signature",
              PartnerSignature.sign(
                  keys.key(job.keyId()), job.keyId(), timestamp, job.commandId(), job.body()))
          .header("X-Root-UUID", claim.trace().rootUuid())
          .header("X-Parent-UUID", claim.trace().parentUuid())
          .header("X-Header-Token", claim.trace().uuid())
          .body(job.body().getBytes(StandardCharsets.UTF_8))
          .exchange((request, response) -> response.getStatusCode().value());
    } catch (RestClientException error) {
      return null; // 응답 유실 가능: 같은 eventId로 재전송하며 수신자가 중복 제거합니다.
    }
  }
}
