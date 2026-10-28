package com.titanexchange.bitcoin;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** regtest 전용 RPC. 개인키를 읽거나 출금 트랜잭션을 만드는 메서드는 제공하지 않습니다. */
public class BitcoinRpc {
  private final URI endpoint;
  private final Path cookie;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final JsonMapper json = JsonMapper.builder().build();

  public BitcoinRpc(String url, Path cookie) {
    URI uri = URI.create(url);
    if (!"http".equals(uri.getScheme())
        || !"127.0.0.1".equals(uri.getHost())
        || uri.getPort() < 1
        || uri.getUserInfo() != null
        || uri.getQuery() != null
        || uri.getFragment() != null
        || !uri.getPath().matches("/wallet/[a-zA-Z0-9_-]+")) {
      throw new IllegalArgumentException(
          "Bitcoin regtest RPC는 127.0.0.1의 명시적 포트와 wallet 경로가 필요합니다.");
    }
    this.endpoint = uri;
    this.cookie = cookie;
  }

  public record NodeStatus(String chain, long blocks) {}

  public NodeStatus status() {
    JsonNode result = call("getblockchaininfo", List.of());
    if (!"regtest".equals(result.path("chain").asString())) {
      throw new IllegalStateException("BITCOIN_REGTEST_CHAIN_REQUIRED");
    }
    return new NodeStatus("regtest", result.path("blocks").asLong());
  }

  public String receiveAddress(String label) {
    status(); // 설정 실수로 실제 네트워크 지갑에 주소를 발급하지 않습니다.
    String address;
    try {
      JsonNode found = call("getaddressesbylabel", List.of(label));
      if (found.size() != 1) throw new IllegalStateException("BITCOIN_ADDRESS_LABEL_AMBIGUOUS");
      address = found.propertyNames().iterator().next();
    } catch (RpcFailure error) {
      if (error.code != -11) throw error; // 이 label이 없는 경우만 새로 발급합니다.
      address = call("getnewaddress", List.of(label, "bech32")).asString();
    }
    verifyAddress(address, label);
    return address;
  }

  public void verifyAddress(String address, String label) {
    JsonNode info = call("getaddressinfo", List.of(address));
    boolean labelFound = false;
    for (JsonNode item : info.path("labels")) {
      if (label.equals(item.asString())) labelFound = true;
    }
    if (!address.startsWith("bcrt1")
        || !info.path("ismine").asBoolean()
        || info.path("ischange").asBoolean()
        || !labelFound) {
      throw new IllegalStateException("BITCOIN_ADDRESS_WALLET_MISMATCH");
    }
  }

  public record Payment(
      String transactionHash,
      long outputIndex,
      String address,
      java.math.BigDecimal amount,
      int confirmations,
      boolean valid) {
    public String key() {
      return transactionHash + ":" + outputIndex;
    }
  }

  public record Scan(String tip, String nextBlock, List<Payment> payments) {}

  public String currentTip() {
    JsonNode info = call("getblockchaininfo", List.of());
    if (!"regtest".equals(info.path("chain").asString()))
      throw new IllegalStateException("BITCOIN_REGTEST_CHAIN_REQUIRED");
    return info.path("bestblockhash").asString();
  }

  public Scan scan(String block) {
    String tip = currentTip();
    JsonNode result = call("listsinceblock", List.of(block, 1, false, true));
    // 운영 대량 백필은 별도 배치가 필요합니다. 초과 시 위치를 전진시키지 않습니다.
    if (result.path("transactions").size() + result.path("removed").size() > 1000)
      throw new IllegalStateException("BITCOIN_BACKFILL_LIMIT_EXCEEDED");
    Map<String, Payment> payments = new LinkedHashMap<>();
    for (JsonNode item : result.path("removed")) {
      if ("receive".equals(item.path("category").asString())) {
        var payment = payment(item, item.path("txid").asString(), 0, false);
        payments.put(payment.key(), payment);
      }
    }
    for (JsonNode item : result.path("transactions")) {
      if ("receive".equals(item.path("category").asString())) {
        int confirmations = item.path("confirmations").asInt();
        var payment =
            payment(
                item,
                item.path("txid").asString(),
                confirmations,
                confirmations >= 0 && !item.path("abandoned").asBoolean());
        payments.put(payment.key(), payment);
      }
    }
    return new Scan(tip, result.path("lastblock").asString(), List.copyOf(payments.values()));
  }

  public Payment payment(String transactionHash, long outputIndex) {
    JsonNode result = call("gettransaction", List.of(transactionHash));
    int confirmations = result.path("confirmations").asInt();
    for (JsonNode detail : result.path("details")) {
      if ("receive".equals(detail.path("category").asString())
          && detail.path("vout").asLong() == outputIndex) {
        return payment(
            detail,
            transactionHash,
            confirmations,
            confirmations >= 0 && !detail.path("abandoned").asBoolean());
      }
    }
    throw new IllegalStateException("BITCOIN_RECEIVE_OUTPUT_MISSING");
  }

  private Payment payment(JsonNode item, String hash, int confirmations, boolean valid) {
    return new Payment(
        hash,
        item.path("vout").asLong(),
        item.path("address").asString(),
        new java.math.BigDecimal(item.path("amount").asString()),
        Math.max(0, confirmations),
        valid);
  }

  private JsonNode call(String method, List<?> params) {
    try {
      String credential = Files.readString(cookie).trim();
      if (!credential.contains(":")) throw new IllegalStateException("BITCOIN_COOKIE_INVALID");
      String id = UUID.randomUUID().toString();
      String body =
          json.writeValueAsString(
              Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
      var request =
          HttpRequest.newBuilder(endpoint)
              .timeout(Duration.ofSeconds(5))
              .header("Content-Type", "application/json")
              .header(
                  "Authorization",
                  "Basic "
                      + Base64.getEncoder()
                          .encodeToString(credential.getBytes(StandardCharsets.UTF_8)))
              .POST(HttpRequest.BodyPublishers.ofString(body))
              .build();
      var response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) throw new IllegalStateException("BITCOIN_RPC_HTTP_FAILURE");
      JsonNode parsed = json.readTree(response.body());
      if (!id.equals(parsed.path("id").asString()))
        throw new IllegalStateException("BITCOIN_RPC_ID_MISMATCH");
      if (parsed.hasNonNull("error"))
        throw new RpcFailure(parsed.path("error").path("code").asInt());
      if (!parsed.hasNonNull("result"))
        throw new IllegalStateException("BITCOIN_RPC_RESULT_MISSING");
      return parsed.get("result");
    } catch (RpcFailure error) {
      throw error;
    } catch (RuntimeException error) {
      throw new IllegalStateException("BITCOIN_RPC_INVALID_RESPONSE");
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("BITCOIN_RPC_INTERRUPTED");
    } catch (java.io.IOException error) {
      // 쿠키·응답 본문·URL을 예외에 포함하지 않습니다.
      throw new IllegalStateException("BITCOIN_RPC_UNAVAILABLE");
    }
  }

  static class RpcFailure extends RuntimeException {
    final int code;

    RpcFailure(int code) {
      super("BITCOIN_RPC_ERROR_" + code);
      this.code = code;
    }
  }
}
