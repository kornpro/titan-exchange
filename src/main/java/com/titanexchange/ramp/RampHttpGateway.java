package com.titanexchange.ramp;

import com.titanexchange.config.HttpsEndpoint;
import com.titanexchange.logging.*;
import com.titanexchange.partner.PartnerSignature;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 전송 성공 HTTP만으로 돈을 확정하지 않습니다. 응답 원문·단계·금액은 다시 검증합니다. */
public final class RampHttpGateway implements RampGateway {
  private final URI base;
  private final String key;
  private final byte[] secret;
  private final RestClient client;
  private final JsonMapper json = JsonMapper.builder().build();

  public RampHttpGateway(String url, String key, byte[] secret, RestClient client) {
    base = HttpsEndpoint.require(url);
    if (base.getRawQuery() != null
        || (!base.getPath().isEmpty() && !base.getPath().equals("/"))
        || key == null
        || !key.matches("[A-Za-z0-9_-]{1,64}")
        || secret.length < 32) throw new IllegalArgumentException("Ramp HTTPS 주소와 서명 키 설정 오류");
    this.key = key;
    this.secret = secret.clone();
    this.client = client;
  }

  public RampReply lookup(RampRow r, String phase) {
    return call(HttpMethod.GET, r, phase, "");
  }

  public RampReply submit(RampRow r, String phase) {
    boolean input = phase.equals("FUNDING") || phase.equals("REFUND");
    var amount = phase.equals("REFUND") ? r.funded() : input ? r.inputAmount() : r.outputAmount();
    String body =
        json.writeValueAsString(
            Map.of(
                "rampId",
                r.id().toString(),
                "phase",
                phase,
                "asset",
                input ? r.inputAsset() : r.outputAsset(),
                "amount",
                amount.toPlainString(),
                "beneficiary",
                input ? r.source() : r.beneficiary(),
                "deadline",
                r.fundingDueAt().toString()));
    return call(HttpMethod.POST, r, phase, body);
  }

  private RampReply call(HttpMethod method, RampRow r, String phase, String body) {
    if (TransactionSynchronizationManager.isActualTransactionActive())
      throw new IllegalStateException("외부 호출 중 DB 트랜잭션 금지");
    if (!java.util.Set.of("FUNDING", "PAYOUT", "REFUND").contains(phase))
      throw new IllegalArgumentException("Ramp 단계 오류");
    String id = r.id() + ":" + phase, path = "/ramps/" + r.id() + "/" + phase;
    long stamp = Instant.now().getEpochSecond();
    var trace = MdcScope.current();
    if (trace == null) trace = TraceContext.root();
    try {
      return client
          .method(method)
          .uri(base.resolve(path))
          .contentType(MediaType.APPLICATION_JSON)
          .header("X-Header-Token", trace.uuid())
          .header("X-Root-UUID", trace.rootUuid())
          .header("X-Parent-UUID", trace.parentUuid() == null ? trace.uuid() : trace.parentUuid())
          .header("Idempotency-Key", id)
          .header("X-Partner-Key-Id", key)
          .header("X-Partner-Timestamp", Long.toString(stamp))
          .header(
              "X-Partner-Signature",
              PartnerSignature.sign(
                  secret, key, stamp, id, method.name() + "\n" + path + "\n" + body))
          .body(body.getBytes(StandardCharsets.UTF_8))
          .exchange(
              (request, response) -> {
                byte[] bytes = response.getBody().readNBytes(65537);
                if (bytes.length > 65536) return RampReply.unknown();
                String text = new String(bytes, StandardCharsets.UTF_8);
                int status = response.getStatusCode().value();
                long timestamp =
                    Long.parseLong(response.getHeaders().getFirst("X-Partner-Timestamp"));
                if (!key.equals(response.getHeaders().getFirst("X-Partner-Key-Id"))
                    || !PartnerSignature.verify(
                        secret,
                        key,
                        timestamp,
                        id,
                        status + "\n" + text,
                        response.getHeaders().getFirst("X-Partner-Signature"),
                        Instant.now().getEpochSecond())) return RampReply.unknown();
                RampReply result = json.readValue(text, RampReply.class);
                if (result == null || result.status() == null) return RampReply.unknown();
                if (status == 404
                    && method == HttpMethod.GET
                    && "NOT_FOUND".equals(result.status())
                    && r.id().toString().equals(result.rampId())
                    && phase.equals(result.phase())) return result;
                return status == 200 ? result : RampReply.unknown();
              });
    } catch (RuntimeException failure) {
      return RampReply.unknown();
    }
  }
}
