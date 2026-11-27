package example;

import com.titanexchange.common.PollingWorkers;
import org.slf4j.LoggerFactory;
import java.time.Duration;
import java.util.concurrent.*;

public class Example {
  public static void main(String[] args) throws Exception {
    var handled = new CountDownLatch(1);
    var workers = new PollingWorkers("example", 1, () -> {
      handled.countDown();
      return false;
    }, LoggerFactory.getLogger(Example.class), Duration.ofMillis(10), Duration.ofSeconds(2));
    try {
      workers.start();
      if (!handled.await(2, TimeUnit.SECONDS)) throw new AssertionError("worker");
    } finally { workers.stop(); }
    System.out.println("PASS: explicit worker lifetime");
  }
}
