package com.titanexchange.settlement;

import com.titanexchange.config.HttpsEndpoint;
import com.titanexchange.partner.PartnerSignature;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 요청과 응답 모두 서명합니다. HTTP 200만으로 지급 확정을 믿지 않습니다. */
public class SettlementHttpGateway implements SettlementGateway {
  private final URI base;
  private final String keyId;
  private final byte[] secret;
  private final RestClient client;
  private final JsonMapper json = JsonMapper.builder().build();

  public SettlementHttpGateway(String url, String keyId, byte[] secret, RestClient client) {
    this.base = HttpsEndpoint.require(url);
    if (base.getRawQuery() != null
        || !base.getPath().isEmpty() && !base.getPath().equals("/")
        || keyId == null
        || !keyId.matches("[A-Za-z0-9_-]{1,64}")
        || secret.length < 32)
      throw new IllegalArgumentException("정산 금융기관 HTTPS 기본 주소와 서명 키 설정을 확인하세요.");
    this.keyId = keyId;
    this.secret = secret.clone();
    this.client = client;
  }

  public SettlementReply lookup(SettlementRow row) {
    return call(HttpMethod.GET, row, "");
  }

  public SettlementReply submit(SettlementRow row) {
    String body =
        json.writeValueAsString(
            Map.of(
                "settlementId",
                row.id(),
                "partnerId",
                row.partnerId(),
                "asset",
                row.asset(),
                "beneficiary",
                row.beneficiary(),
                "amount",
                row.amount().toPlainString(),
                "fee",
                row.fee().toPlainString()));
    return call(HttpMethod.POST, row, body);
  }

  private SettlementReply call(HttpMethod method, SettlementRow row, String body) {
    if (TransactionSynchronizationManager.isActualTransactionActive())
      throw new IllegalStateException("외부 호출 중 DB 거래 금지");
    String path = "/settlements/" + row.id();
    long timestamp = Instant.now().getEpochSecond();
    var trace = com.titanexchange.logging.MdcScope.current();
    if (trace == null) trace = com.titanexchange.logging.TraceContext.root();
    try {
      return client
          .method(method)
          .uri(base.resolve(path))
          .contentType(MediaType.APPLICATION_JSON)
          .header("X-Header-Token", trace.uuid())
          .header("X-Root-UUID", trace.rootUuid())
          .header("X-Parent-UUID", trace.parentUuid() == null ? trace.uuid() : trace.parentUuid())
          .header("X-Partner-Key-Id", keyId)
          .header("X-Partner-Timestamp", Long.toString(timestamp))
          .header("Idempotency-Key", row.id())
          .header(
              "X-Partner-Signature",
              PartnerSignature.sign(
                  secret, keyId, timestamp, row.id(), method.name() + "\n" + path + "\n" + body))
          .body(body.getBytes(StandardCharsets.UTF_8))
          .exchange(
              (request, response) -> {
                byte[] bytes = response.getBody().readNBytes(65537);
                if (bytes.length > 65536) return SettlementReply.unknown();
                String text = new String(bytes, StandardCharsets.UTF_8);
                long stamp = Long.parseLong(response.getHeaders().getFirst("X-Partner-Timestamp"));
                int status = response.getStatusCode().value();
                if (!keyId.equals(response.getHeaders().getFirst("X-Partner-Key-Id"))
                    || !PartnerSignature.verify(
                        secret,
                        keyId,
                        stamp,
                        row.id(),
                        status + "\n" + text,
                        response.getHeaders().getFirst("X-Partner-Signature"),
                        Instant.now().getEpochSecond())) return SettlementReply.unknown();
                SettlementReply reply = json.readValue(text, SettlementReply.class);
                if (reply == null || reply.status() == null) return SettlementReply.unknown();
                if (status == 404
                    && method == HttpMethod.GET
                    && "NOT_FOUND".equals(reply.status())
                    && row.id().equals(reply.settlementId())) return reply;
                return status == 200 ? reply : SettlementReply.unknown();
              });
    } catch (RuntimeException e) {
      return SettlementReply.unknown();
    }
  }
}
