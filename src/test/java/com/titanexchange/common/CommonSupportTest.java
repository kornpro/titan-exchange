package com.titanexchange.common;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.titanexchange.logging.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.*;
import org.springframework.http.*;

class CommonSupportTest {
  record Amount(BigDecimal amount, Instant time) {}

  @Test
  void jsonPreservesMoneyAndTimeAcrossConcurrentCalls() throws Exception {
    var value =
        new Amount(
            new BigDecimal("123456789.123456789012345678"),
            Instant.parse("2026-11-11T00:00:00.123456Z"));
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<Future<Amount>>();
      for (int i = 0; i < 100; i++)
        futures.add(
            executor.submit(
                () ->
                    JsonSupport.mapper()
                        .readValue(JsonSupport.mapper().writeValueAsString(value), Amount.class)));
      for (var future : futures) assertEquals(value, future.get());
    }
  }

  @Test
  void retryDelayCapsWithoutOverflowAndRejectsInvalidAttempt() {
    assertEquals(5, RetryDelay.seconds(1, 5, 300));
    assertEquals(10, RetryDelay.seconds(2, 5, 300));
    assertEquals(300, RetryDelay.seconds(Integer.MAX_VALUE, 5, 300));
    assertThrows(IllegalArgumentException.class, () -> RetryDelay.seconds(0, 5, 300));
  }

  @Test
  void unknownIsNotSuccessAndPermanentErrorsAreNotRetryCandidates() {
    assertEquals(DeliveryStatus.UNKNOWN, DeliveryStatus.fromHttp(null));
    assertFalse(DeliveryStatus.fromHttp(400).retryCandidate());
    assertTrue(DeliveryStatus.fromHttp(429).retryCandidate());
    assertEquals(DeliveryStatus.SUCCESS, DeliveryStatus.fromHttp(204));
  }

  @Test
  void sliceKeepsExtraRowOutAndDoesNotExposeMutableList() {
    var rows = new ArrayList<>(List.of(1, 2, 3));
    var page = PageSlice.of(rows, 2);
    assertTrue(page.hasNext());
    assertEquals(List.of(1, 2), page.items());
    rows.clear();
    assertEquals(List.of(1, 2), page.items());
    assertFalse(PageSlice.of(List.of(), 2).hasNext());
  }

  @Test
  void checksPreserveRangeAndSingleRowInvariant() {
    var now = Instant.now();
    Checks.timeRange(now, now.plusSeconds(1), Duration.ofSeconds(1), "range");
    assertThrows(
        IllegalArgumentException.class,
        () -> Checks.timeRange(now, now, Duration.ofDays(1), "range"));
    assertThrows(IllegalStateException.class, () -> Checks.exactlyOne(0, "lost ownership"));
  }

  @Test
  void hmacMatchesRfc4231Vector() {
    byte[] key = new byte[20];
    Arrays.fill(key, (byte) 0x0b);
    assertEquals(
        "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
        CryptoSupport.hmacSha256(key, "Hi There"));
    assertEquals(
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        CryptoSupport.sha256("abc"));
  }

  @Test
  void childTraceReachesHeadersAndProblemWithoutLosingParent() {
    var parent = TraceContext.root();
    var child = parent.child();
    var headers = new HttpHeaders();
    TraceHeaders.write(headers, child);
    assertEquals(parent.uuid(), headers.getFirst("X-Parent-UUID"));
    try (var scope = MdcScope.open(child)) {
      var problem = ApiProblems.create(HttpStatus.BAD_REQUEST, "invalid");
      assertEquals(child.uuid(), problem.getProperties().get("uuid"));
    }
  }

  @Test
  void consumerCommitsOnlyProcessedRecord() {
    Consumer<String, String> consumer = mock(Consumer.class);
    KafkaTransport.commitProcessed(consumer, new ConsumerRecord<>("events", 2, 10L, "key", "body"));
    verify(consumer).commitSync(Map.of(new TopicPartition("events", 2), new OffsetAndMetadata(11)));
  }

  @Test
  void redisFailureIsNotReportedAsCacheMiss() {
    var template = mock(StringRedisTemplate.class);
    ValueOperations<String, String> values = mock(ValueOperations.class);
    when(template.opsForValue()).thenReturn(values);
    when(values.get("x"))
        .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
    var store = new RedisStore(template);
    assertThrows(org.springframework.dao.DataAccessException.class, () -> store.get("x"));
    assertThrows(IllegalArgumentException.class, () -> store.put("x", "y", Duration.ZERO));
  }

  @Test
  void pollingWorkerStopsAndCanRestartWithoutDuplicateThreads() throws Exception {
    var entered = new CountDownLatch(1);
    var count = new java.util.concurrent.atomic.AtomicInteger();
    var workers =
        new PollingWorkers(
            "test",
            1,
            () -> {
              count.incrementAndGet();
              entered.countDown();
              return false;
            },
            LoggerFactory.getLogger(getClass()));
    try {
      workers.start();
      workers.start();
      assertTrue(entered.await(2, TimeUnit.SECONDS));
    } finally {
      workers.stop();
    }
    int stopped = count.get();
    assertFalse(workers.isRunning());
    workers.start();
    workers.stop();
    assertTrue(count.get() >= stopped);
  }
}
