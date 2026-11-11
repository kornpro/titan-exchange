package com.titanexchange.common;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RestClientsTest {
  @Test
  void doesNotFollowRedirectOrRetryFailedPost() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var failed = new AtomicInteger();
    var target = new AtomicInteger();
    server.createContext(
        "/redirect",
        e -> {
          e.getResponseHeaders().set("Location", "/target");
          e.sendResponseHeaders(302, -1);
          e.close();
        });
    server.createContext(
        "/target",
        e -> {
          target.incrementAndGet();
          e.sendResponseHeaders(200, -1);
          e.close();
        });
    server.createContext(
        "/failed",
        e -> {
          failed.incrementAndGet();
          e.sendResponseHeaders(503, -1);
          e.close();
        });
    server.start();
    try (var transport = RestClients.transport(Duration.ofSeconds(1))) {
      var client = RestClients.create(transport, Duration.ofSeconds(1));
      String url = "http://127.0.0.1:" + server.getAddress().getPort();
      int redirect =
          client
              .get()
              .uri(url + "/redirect")
              .exchange((request, response) -> response.getStatusCode().value());
      int failure =
          client
              .post()
              .uri(url + "/failed")
              .body("test")
              .exchange((request, response) -> response.getStatusCode().value());
      assertEquals(302, redirect);
      assertEquals(0, target.get());
      assertEquals(503, failure);
      assertEquals(1, failed.get());
    } finally {
      server.stop(0);
    }
  }
}
