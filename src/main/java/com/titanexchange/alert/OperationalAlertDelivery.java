package com.titanexchange.alert;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import java.net.URI;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public class OperationalAlertDelivery {
  private static final Logger log = LoggerFactory.getLogger(OperationalAlertDelivery.class);
  private final RestClient client;
  private final URI endpoint;
  private final String token;

  public OperationalAlertDelivery(RestClient client, URI endpoint, String token) {
    this.client = client;
    this.endpoint = endpoint;
    this.token = token;
  }

  public record Message(String alertId, String kind, String sourceId) {}

  public boolean send(OperationalAlert alert) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("경보 HTTP 호출은 DB 트랜잭션 밖에서 실행합니다.");
    }
    UUID root =
        UUID.fromString(
            switch (alert.kind()) {
              case "KAFKA_HEALTH_ATTENTION",
                  "KAFKA_HEALTH_RECOVERED",
                  "BITCOIN_WALLET_MISMATCH",
                  "BITCOIN_WALLET_REVIEW",
                  "BITCOIN_WALLET_UNAVAILABLE" ->
                  alert.sourceId();
              default -> alert.id();
            });
    TraceContext trace = TraceContext.childOf(root, root);
    try (MdcScope ignored = MdcScope.open(trace)) {
      log.warn(
          "OPERATIONAL_ALERT_STARTED kind={} source_id={} attempt={}",
          alert.kind(),
          alert.sourceId(),
          alert.attemptCount());
      try {
        var request =
            client
                .post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", alert.id())
                .header("X-Root-UUID", trace.rootUuid())
                .header("X-Parent-UUID", trace.parentUuid())
                .header("X-Header-Token", trace.uuid());
        if (!token.isBlank()) request.header("Authorization", "Bearer " + token);
        // 재전송에서도 본문과 경보 ID는 같습니다. 실행 UUID만 새로 만듭니다.
        var body = new Message(alert.id(), alert.kind(), alert.sourceId());
        int status = request.body(body).exchange((req, res) -> res.getStatusCode().value());
        log.info("OPERATIONAL_ALERT_FINISHED http_status={}", status);
        return status >= 200 && status < 300;
      } catch (RestClientException error) {
        log.error("OPERATIONAL_ALERT_DELIVERY_UNKNOWN");
        return false;
      }
    }
  }
}
