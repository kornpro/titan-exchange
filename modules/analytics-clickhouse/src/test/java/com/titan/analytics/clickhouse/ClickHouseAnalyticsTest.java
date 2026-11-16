package com.titan.analytics.clickhouse;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ClickHouseAnalyticsTest {
  @Test
  void rejectsSqlInjectionAndSurfacesStorageFailure() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var received = new ArrayList<String>();
    server.createContext(
        "/",
        exchange -> {
          received.add(new String(exchange.getRequestBody().readAllBytes()));
          exchange.sendResponseHeaders(503, -1);
          exchange.close();
        });
    server.start();
    try {
      var store =
          new ClickHouseAnalytics(
              URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test", "test");
      assertThrows(IllegalArgumentException.class, () -> store.report("x' OR 1=1", 24));
      assertTrue(received.isEmpty());
      assertThrows(IllegalStateException.class, () -> store.report("test", 24));
      assertTrue(received.getFirst().contains("FINAL"));
    } finally {
      server.stop(0);
    }
  }
}
