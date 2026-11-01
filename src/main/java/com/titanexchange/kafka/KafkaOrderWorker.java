package com.titanexchange.kafka;

import java.time.Duration;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** 발행과 수신은 서로 다른 스레드입니다. 실패한 세션은 닫고 미완료 위치부터 재개합니다. */
@Component
@ConditionalOnProperty(name = "titan.kafka.enabled", havingValue = "true")
public class KafkaOrderWorker implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(KafkaOrderWorker.class);
  private final DataSource dataSource;
  private final KafkaOrderClients clients;
  private final KafkaOrderPublisher publisher;
  private final KafkaOrderReceiver receiver;
  private final boolean autoStart;
  private volatile boolean running;
  private List<Thread> threads = List.of();

  public KafkaOrderWorker(
      DataSource dataSource,
      KafkaOrderClients clients,
      KafkaOrderPublisher publisher,
      KafkaOrderReceiver receiver,
      @Value("${titan.kafka.worker-enabled:true}") boolean autoStart) {
    this.dataSource = dataSource;
    this.clients = clients;
    this.publisher = publisher;
    this.receiver = receiver;
    this.autoStart = autoStart;
  }

  @Override
  public boolean isAutoStartup() {
    return autoStart;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public synchronized void start() {
    if (running) return;
    if (threads.stream().anyMatch(Thread::isAlive))
      throw new IllegalStateException("KAFKA_WORKER_STILL_RUNNING");
    running = true;
    threads =
        List.of(
            Thread.ofPlatform().name("kafka-order-publisher").start(this::publishLoop),
            Thread.ofPlatform().name("kafka-order-receiver").start(this::receiveLoop));
  }

  private void publishLoop() {
    while (running) {
      try (var lease = KafkaPublisherLease.acquire(dataSource)) {
        var producer = clients.producer();
        try {
          if (producer.partitionsFor(clients.topic()).size() != 1)
            throw new IllegalStateException("ONE_ORDER_PARTITION_REQUIRED");
          producer.initTransactions();
          while (running) {
            if (!publisher.publishOne(producer, lease)) pause(100);
          }
        } finally {
          producer.close(Duration.ofSeconds(2));
        }
      } catch (Exception error) {
        log.warn("KAFKA_PUBLISH_RETRY type={}", error.getClass().getSimpleName());
        pause(1000);
      }
    }
  }

  private void receiveLoop() {
    while (running) {
      try {
        receiveSession();
      } catch (RuntimeException error) {
        // 잘못된 이벤트를 건너뛰지 않습니다. 확정한 마지막 offset 이후부터 다시 읽습니다.
        log.warn("KAFKA_RECEIVE_RETRY type={}", error.getClass().getSimpleName());
        pause(1000);
      }
    }
  }

  private void receiveSession() {
    var consumer = clients.consumer();
    try {
      if (consumer.partitionsFor(clients.topic()).size() != 1)
        throw new IllegalStateException("ONE_ORDER_PARTITION_REQUIRED");
      consumer.subscribe(List.of(clients.topic()));
      while (running) {
        for (var record : consumer.poll(Duration.ofMillis(200))) {
          if (!running) break;
          receiver.receive(consumer, record);
        }
      }
    } finally {
      consumer.close(Duration.ofSeconds(2));
    }
  }

  private void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      running = false;
    }
  }

  @Override
  public synchronized void stop() {
    running = false;
    for (var thread : threads) {
      try {
        thread.join(15000);
        if (thread.isAlive()) throw new IllegalStateException("KAFKA_WORKER_STOP_UNCONFIRMED");
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("KAFKA_STOP_INTERRUPTED", error);
      }
    }
  }
}
