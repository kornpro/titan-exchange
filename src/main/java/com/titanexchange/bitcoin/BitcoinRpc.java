package com.titanexchange.bitcoin;

import com.titanexchange.common.JsonSupport;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** regtest 전용 RPC. 서명은 노드 지갑이 수행하며 개인키는 애플리케이션으로 가져오지 않습니다. */
public class BitcoinRpc {
  private final URI endpoint;
  private final Path cookie;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final JsonMapper json = JsonSupport.mapper();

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

  public record WalletBalance(
      String block,
      java.math.BigDecimal trusted,
      java.math.BigDecimal pending,
      java.math.BigDecimal immature) {
    public java.math.BigDecimal total() {
      return trusted.add(pending).add(immature);
    }
  }

  public WalletBalance walletBalance() {
    status();
    JsonNode result = call("getbalances", List.of());
    String block = result.path("lastprocessedblock").path("hash").asString();
    if (!block.matches("[0-9a-f]{64}"))
      throw new IllegalStateException("BITCOIN_WALLET_BLOCK_MISSING");
    JsonNode mine = result.path("mine");
    return new WalletBalance(
        block,
        balanceAmount(mine, "trusted"),
        balanceAmount(mine, "untrusted_pending"),
        balanceAmount(mine, "immature"));
  }

  private java.math.BigDecimal balanceAmount(JsonNode mine, String field) {
    if (!mine.hasNonNull(field)) throw new IllegalStateException("BITCOIN_BALANCE_MISSING");
    var amount = new java.math.BigDecimal(mine.path(field).asString());
    if (amount.signum() < 0 || amount.stripTrailingZeros().scale() > 8)
      throw new IllegalStateException("BITCOIN_BALANCE_INVALID");
    return amount;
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

  public record SignedPayment(
      String transactionId, String rawTransaction, java.math.BigDecimal miningFee) {}

  /** 전파하지 않습니다. 반환값을 DB에 커밋한 뒤 broadcast를 호출해야 합니다. */
  public SignedPayment signPayment(String address, java.math.BigDecimal amount) {
    status();
    JsonNode info = call("validateaddress", List.of(address));
    if (!address.startsWith("bcrt1") || !info.path("isvalid").asBoolean())
      throw new InvalidAddress();
    String unsigned =
        call("createrawtransaction", List.of(List.of(), Map.of(address, amount), 0, false))
            .asString();
    JsonNode funded =
        call(
            "fundrawtransaction",
            List.of(unsigned, Map.of("fee_rate", 2, "replaceable", false, "minconf", 3)));
    var fee = new java.math.BigDecimal(funded.path("fee").asString());
    if (fee.signum() < 0 || fee.compareTo(new java.math.BigDecimal("0.001")) > 0)
      throw new IllegalStateException("BITCOIN_MINING_FEE_LIMIT");
    JsonNode signed = call("signrawtransactionwithwallet", List.of(funded.path("hex").asString()));
    if (!signed.path("complete").asBoolean())
      throw new IllegalStateException("BITCOIN_SIGNATURE_INCOMPLETE");
    String raw = signed.path("hex").asString();
    JsonNode decoded = call("decoderawtransaction", List.of(raw));
    int recipients = 0;
    for (JsonNode output : decoded.path("vout")) {
      String destination = output.path("scriptPubKey").path("address").asString();
      if (address.equals(destination)) {
        if (new java.math.BigDecimal(output.path("value").asString()).compareTo(amount) != 0)
          throw new IllegalStateException("BITCOIN_OUTPUT_AMOUNT_MISMATCH");
        recipients++;
      } else {
        JsonNode change = call("getaddressinfo", List.of(destination));
        if (!change.path("ismine").asBoolean() || !change.path("ischange").asBoolean())
          throw new IllegalStateException("BITCOIN_CHANGE_ADDRESS_MISMATCH");
      }
    }
    if (recipients != 1) throw new IllegalStateException("BITCOIN_RECIPIENT_MISMATCH");
    return new SignedPayment(decoded.path("txid").asString(), raw, fee);
  }

  /** null은 해당 지갑에서 거래를 찾지 못한 경우이며, 실패 확정을 뜻하지 않습니다. */
  public Integer withdrawalConfirmations(String transactionId) {
    status();
    try {
      JsonNode result = call("gettransaction", List.of(transactionId));
      if (result.path("abandoned").asBoolean()) return -1;
      return result.path("confirmations").asInt();
    } catch (RpcFailure error) {
      if (error.code == -5) return null;
      throw error;
    }
  }

  public void broadcast(String raw, String expectedId) {
    status();
    String actual = call("sendrawtransaction", List.of(raw)).asString();
    if (!expectedId.equals(actual)) throw new IllegalStateException("BITCOIN_TXID_MISMATCH");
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

  public static class InvalidAddress extends RuntimeException {
    InvalidAddress() {
      super("BITCOIN_REGTEST_ADDRESS_REQUIRED");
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
