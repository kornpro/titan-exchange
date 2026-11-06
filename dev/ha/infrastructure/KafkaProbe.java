import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

/** 실습용 프로브. 실패한 발행을 성공으로 세지 않고 종료 대기에도 한도를 둡니다. */
public class KafkaProbe {
  public static void main(String[] args) throws Exception {
    Properties config = new Properties();
    config.put("bootstrap.servers", "localhost:9092");
    if (args[0].equals("read")) {
      config.put("group.id", "ha-probe");
      config.put("enable.auto.commit", "false");
      config.put("isolation.level", "read_committed");
      config.put("default.api.timeout.ms", "10000");
      try (var consumer = new KafkaConsumer<String,String>(config, new StringDeserializer(), new StringDeserializer())) {
        var partition = new TopicPartition("ha-results", 0);
        consumer.assign(List.of(partition));
        consumer.seekToBeginning(List.of(partition));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        int count = 0;
        while (System.nanoTime() < deadline && count < Integer.parseInt(args[1])) {
          for (var record : consumer.poll(Duration.ofMillis(500))) {
            System.out.println("VALUE=" + record.value());
            count++;
          }
        }
        if (count < Integer.parseInt(args[1])) throw new IllegalStateException("수신 부족");
      }
      return;
    }
    config.put("transactional.id", "titan-ha-probe");
    config.put("acks", "all");
    config.put("enable.idempotence", "true");
    config.put("request.timeout.ms", "2000");
    config.put("delivery.timeout.ms", "6000");
    config.put("max.block.ms", "8000");
    config.put("transaction.timeout.ms", "10000");
    var producer = new KafkaProducer<String,String>(config, new StringSerializer(), new StringSerializer());
    boolean acknowledged = false;
    try {
      producer.initTransactions();
      producer.beginTransaction();
      producer.send(new ProducerRecord<>("ha-results", "stream", args[1])).get(10, TimeUnit.SECONDS);
      producer.commitTransaction();
      acknowledged = true;
      System.out.println("ACKNOWLEDGED=" + args[1]);
    } catch (Exception failure) {
      System.out.println("NOT_ACKNOWLEDGED=" + failure.getClass().getSimpleName());
    } finally {
      producer.close(Duration.ofSeconds(1));
    }
    if (!acknowledged) System.exit(2);
  }
}
