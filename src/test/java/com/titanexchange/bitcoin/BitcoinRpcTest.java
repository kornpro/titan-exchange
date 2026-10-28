package com.titanexchange.bitcoin;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class BitcoinRpcTest {
  @TempDir Path temporary;

  @Test
  void refusesRemoteHostAndNonWalletEndpoints() {
    for (String url :
        new String[] {
          "http://example.com:8332/wallet/test",
          "http://127.0.0.1:8332/",
          "http://user:password@127.0.0.1:8332/wallet/test"
        }) {
      assertThatThrownBy(() -> new BitcoinRpc(url, temporary.resolve("cookie")))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void refusesMainnetBeforeRequestingAnyAddress() throws Exception {
    Path cookie = temporary.resolve("cookie");
    Files.writeString(cookie, "test:secret");
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var json = JsonMapper.builder().build();
    var methods = new java.util.concurrent.CopyOnWriteArrayList<String>();
    server.createContext(
        "/wallet/test",
        exchange -> {
          var request = json.readTree(exchange.getRequestBody().readAllBytes());
          methods.add(request.path("method").asString());
          byte[] response =
              json.writeValueAsBytes(
                  Map.of(
                      "jsonrpc",
                      "2.0",
                      "id",
                      request.path("id").asString(),
                      "result",
                      Map.of("chain", "main", "blocks", 900000)));
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
    try {
      var rpc =
          new BitcoinRpc(
              "http://127.0.0.1:" + server.getAddress().getPort() + "/wallet/test", cookie);
      assertThatThrownBy(() -> rpc.receiveAddress("customer"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("BITCOIN_REGTEST_CHAIN_REQUIRED");
      assertThat(methods).containsExactly("getblockchaininfo");
    } finally {
      server.stop(0);
    }
  }
}
