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
