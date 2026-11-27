package example;

import com.titanexchange.common.RestClients;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.web.client.HttpServerErrorException;

public class Example {
  public static void main(String[] args) throws Exception {
    var calls = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      calls.incrementAndGet();
      exchange.getRequestBody().readAllBytes();
      exchange.sendResponseHeaders(503, -1);
      exchange.close();
    });
    server.start();
    try (var transport = RestClients.transport(Duration.ofSeconds(1))) {
      var client = RestClients.create(transport, Duration.ofSeconds(1));
      try {
        client.post()
            .uri("http://127.0.0.1:" + server.getAddress().getPort())
            .body("example")
            .retrieve()
            .toBodilessEntity();
        throw new AssertionError("503 was swallowed");
      } catch (HttpServerErrorException expected) {
        if (calls.get() != 1) throw new AssertionError("unexpected retry");
      }
    } finally {
      server.stop(0);
    }
    System.out.println("PASS: local HTTP failure, no hidden retry, owned client closed");
  }
}
