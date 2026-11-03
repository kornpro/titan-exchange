package com.titanexchange.trading;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.json.JsonMapper;

/** 동일 조건의 전달 구간 진단 도구입니다. 금융 거래 전체의 벤치마크가 아닙니다. */
public final class QueueComparison {
  private record Message(int sequence, long offeredAt) {}

  record Result(
      String queue,
      int capacity,
      int targetPerSecond,
      int seconds,
      int planned,
      int attempted,
      int skipped,
      int accepted,
      int rejected,
      int consumed,
      double acceptedPerSecond,
      double drainedPerSecond,
      double p50Micros,
      double p99Micros,
      double maxMicros,
      double processCpuCorePercent,
      long producerAllocatedBytes,
      long consumerAllocatedBytes,
      double allocationBytesPerAttempt,
      long gcCount,
      long gcMillis) {}

  record Report(
      Instant recordedAt,
      String javaVersion,
      String os,
      String architecture,
      int processors,
      long maxHeapBytes,
      int warmupSeconds,
      Result result) {}

  private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
  private static final OperatingSystemMXBean OS =
      (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();

  public static void main(String[] args) throws Exception {
    if (args.length != 6)
      throw new IllegalArgumentException("type rate seconds warmup trial directory required");
    String type = args[0];
    int rate = Integer.parseInt(args[1]);
    int seconds = Integer.parseInt(args[2]);
    int warmup = Integer.parseInt(args[3]);
    if (rate < 1 || rate > 100000 || seconds < 1 || seconds > 30 || warmup < 1 || warmup > 30)
      throw new IllegalArgumentException("rate 1..100000, seconds/warmup 1..30 required");
    if (!args[4].matches("[0-9]{1,3}"))
      throw new IllegalArgumentException("numeric trial required");
    if (THREADS.isThreadAllocatedMemorySupported()) THREADS.setThreadAllocatedMemoryEnabled(true);
    run(type, rate, warmup);
    var result = run(type, rate, seconds);
    var report =
        new Report(
            Instant.now(),
            System.getProperty("java.runtime.version"),
            System.getProperty("os.name"),
            System.getProperty("os.arch"),
            Runtime.getRuntime().availableProcessors(),
            Runtime.getRuntime().maxMemory(),
            warmup,
            result);
    Path directory = Path.of(args[5]);
    Files.createDirectories(directory);
    Path file = directory.resolve(type + "-" + rate + "-" + args[4] + ".json");
    Files.writeString(
        file,
        JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(report));
    System.out.println("QUEUE_COMPARISON_REPORT " + file);
  }

  static Result run(String type, int rate, int seconds) throws Exception {
    int capacity = 1024;
    CommandQueue<Message> queue = CommandQueue.create(type, capacity);
    int planned = Math.multiplyExact(rate, seconds);
    long[] latencies = new long[planned];
    int[] consumed = {0};
    long[] consumedSum = {0};
    long[] consumerAllocated = {-1};
    var done = new AtomicBoolean();
    var failure = new AtomicReference<Throwable>();
    var ready = new CountDownLatch(1);
    var start = new CountDownLatch(1);
    Thread consumer =
        Thread.ofPlatform()
            .name("queue-comparison-consumer")
            .unstarted(
                () -> {
                  ready.countDown();
                  try {
                    start.await();
                    long allocationBefore = allocated();
                    int last = -1;
                    while (!done.get() || queue.size() > 0) {
                      Message message = queue.poll(1, TimeUnit.MILLISECONDS);
                      if (message == null) continue;
                      if (message.sequence() <= last)
                        throw new IllegalStateException("duplicate or reversed input");
                      last = message.sequence();
                      latencies[consumed[0]++] = System.nanoTime() - message.offeredAt();
                      consumedSum[0] += message.sequence();
                    }
                    consumerAllocated[0] = delta(allocated(), allocationBefore);
                  } catch (Throwable error) {
                    failure.set(error);
                  }
                });
    consumer.start();
    ready.await();
    int attempted = 0, accepted = 0, rejected = 0;
    long acceptedSum = 0;
    long beforeGcCount = gcCount();
    long beforeGcMillis = gcMillis();
    long cpuBefore = OS.getProcessCpuTime();
    long beforeAllocation = allocated();
    long begun = System.nanoTime();
    long interval = TimeUnit.SECONDS.toNanos(1) / rate;
    Object admissionGate = new Object();
    start.countDown();
    try {
      for (int slot = 0; slot < planned; slot++) {
        long due = begun + slot * interval;
        while (System.nanoTime() < due) LockSupport.parkNanos(due - System.nanoTime());
        long now = System.nanoTime();
        // 늦어진 발생기가 한꺼번에 몰아 보내지 않도록 놓친 시간 슬롯은 건너뜁니다.
        long missed = (now - due) / interval;
        slot += (int) Math.min(missed, planned - slot);
        if (slot >= planned) break;
        if (failure.get() != null)
          throw new IllegalStateException("consumer failed", failure.get());
        attempted++;
        synchronized (admissionGate) {
          if (queue.offer(new Message(slot, System.nanoTime()))) {
            accepted++;
            acceptedSum += slot;
          } else rejected++;
        }
      }
    } finally {
      done.set(true);
      consumer.join(6000);
      if (consumer.isAlive()) {
        consumer.interrupt();
        consumer.join(1000);
        throw new IllegalStateException("consumer did not drain within deadline");
      }
    }
    long elapsed = System.nanoTime() - begun;
    long cpuAfter = OS.getProcessCpuTime();
    long cpuNanos = cpuBefore < 0 || cpuAfter < 0 ? -1 : cpuAfter - cpuBefore;
    long producerAllocated = delta(allocated(), beforeAllocation);
    long gcCount = gcCount() - beforeGcCount;
    long gcMillis = gcMillis() - beforeGcMillis;
    if (failure.get() != null) throw new IllegalStateException("consumer failed", failure.get());
    if (accepted != consumed[0] || acceptedSum != consumedSum[0] || queue.size() != 0)
      throw new IllegalStateException("delivery conservation failed");
    Arrays.sort(latencies, 0, consumed[0]);
    double allocation =
        producerAllocated < 0 || consumerAllocated[0] < 0 || attempted == 0
            ? -1
            : (producerAllocated + consumerAllocated[0]) / (double) attempted;
    return new Result(
        type,
        capacity,
        rate,
        seconds,
        planned,
        attempted,
        planned - attempted,
        accepted,
        rejected,
        consumed[0],
        accepted / (double) seconds,
        accepted * 1_000_000_000.0 / elapsed,
        percentile(latencies, consumed[0], 0.5),
        percentile(latencies, consumed[0], 0.99),
        percentile(latencies, consumed[0], 1),
        cpuNanos < 0 ? -1 : cpuNanos * 100.0 / elapsed,
        producerAllocated,
        consumerAllocated[0],
        allocation,
        gcCount,
        gcMillis);
  }

  private static long allocated() {
    return THREADS.isThreadAllocatedMemorySupported()
        ? THREADS.getThreadAllocatedBytes(Thread.currentThread().threadId())
        : -1;
  }

  private static long delta(long after, long before) {
    return after < 0 || before < 0 ? -1 : after - before;
  }

  private static double percentile(long[] sorted, int size, double fraction) {
    return size == 0 ? -1 : sorted[Math.max(0, (int) Math.ceil(size * fraction) - 1)] / 1000.0;
  }

  private static long gcCount() {
    return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(b -> Math.max(0, b.getCollectionCount()))
        .sum();
  }

  private static long gcMillis() {
    return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(b -> Math.max(0, b.getCollectionTime()))
        .sum();
  }
}
