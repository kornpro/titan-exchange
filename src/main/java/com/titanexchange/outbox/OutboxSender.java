package com.titanexchange.outbox;

import java.net.URI;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public class OutboxSender {
  private final RestClient client;
  private final URI endpoint;
  private final String token;

  public OutboxSender(RestClient client, URI endpoint, String token) {
    this.client = client;
    this.endpoint = endpoint;
    this.token = token;
  }

  public DeliveryResult send(OutboxStore.Claim claim) {
    if (TransactionSynchronizationManager.isActualTransactionActive())
      throw new IllegalStateException("외부 호출 중 DB 트랜잭션을 유지하면 안 됩니다.");
    if (!claim.job().destination().equals("ORDER_RESULT") || claim.job().body() == null)
      return new DeliveryResult("FAILED", false, null, "INVALID_DESTINATION_OR_BODY");
    try {
      var request =
          client
              .post()
              .uri(endpoint)
              .contentType(MediaType.APPLICATION_JSON)
              .header("Idempotency-Key", claim.job().deliveryKey())
              .header("X-Root-UUID", claim.trace().rootUuid())
              .header("X-Parent-UUID", claim.trace().parentUuid())
              .header("X-Header-Token", claim.trace().uuid());
      if (!token.isBlank()) request.header("Authorization", "Bearer " + token);
      int status =
          request.body(claim.job().body()).exchange((req, res) -> res.getStatusCode().value());
      return DeliveryResult.http(status);
    } catch (RestClientException error) {
      // 토큰, URL, 응답 본문이나 예외 원문을 로그에 넣지 않습니다.
      return DeliveryResult.unknown();
    }
  }
}
