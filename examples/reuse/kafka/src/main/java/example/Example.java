package example;

import com.titanexchange.common.KafkaTransport;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.serialization.StringSerializer;
import java.util.concurrent.TimeUnit;

public class Example {
  public static void main(String[] args) throws Exception {
    try (var producer = new MockProducer<String, String>(true, null, new StringSerializer(), new StringSerializer())) {
      KafkaTransport.send(producer, "example.events", 0, "id-1", "body").get(2, TimeUnit.SECONDS);
      if (producer.history().size() != 1) throw new AssertionError("send");
    }
    System.out.println("PASS: producer contract; real broker: dev/kafka/verify.py");
  }
}
