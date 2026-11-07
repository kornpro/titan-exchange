package com.titanexchange.rustlab;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** 마이크로 진단 도구. HTTP 지연 또는 거래소 처리량을 측정하지 않습니다. */
public final class FeeComparison {
  private static volatile long sink;
  private static final int CALLS_PER_SAMPLE = 16;
  private static final long WARMUP_NANOS = 500_000_000L;
  private static final long MEASURE_NANOS = 1_000_000_000L;

  @FunctionalInterface
  private interface Operation { long run(int iteration); }

  public static void main(String[] args) {
    Locale.setDefault(Locale.ROOT);
    Path library = Path.of(args[0]);
    int fork = Integer.parseInt(args[1]);
    String collector = args[2];
    System.out.println("gc,fork,mode,batch,calls,wallNs,cpuNs,bytes,gcCount,gcMillis,p50BlockMeanNs,p99BlockMeanNs,samples,nativeBufferBytes,heapUsedBytes,checksum");
    // 순서를 번갈아 JVM의 이전 작업/온도 효과가 한 구현에만 몰리지 않게 합니다.
    String[] modes = fork % 2 == 0
        ? new String[] {"rust-copy", "java-long", "java-bigint"}
        : new String[] {"java-bigint", "java-long", "rust-copy"};
    for (int batch : new int[] {1, 32, 1024}) {
      for (String mode : modes) {
        long[] amounts = new long[batch];
        long[] output = new long[batch];
        var random = new Random(7107);
        for (int i = 0; i < batch; i++) amounts[i] = random.nextLong() & Long.MAX_VALUE;
        try (var rust = new RustFees(library, batch)) {
          Operation operation = iteration -> {
            amounts[0] = iteration * 10001L;
            switch (mode) {
              case "java-bigint" -> JavaFees.reference(amounts, 17, output);
              case "java-long" -> JavaFees.optimized(amounts, 17, output);
              case "rust-copy" -> rust.calculate(amounts, 17, output);
              default -> throw new IllegalArgumentException(mode);
            }
            return output[iteration % batch];
          };
          measure(operation, mode, batch, fork, collector, mode.equals("rust-copy") ? batch * 16 : 0);
        }
      }
    }
    try (var rust = new RustFees(library, 1)) {
      measure(iteration -> rust.echo(iteration), "ffi-echo", 1, fork, collector, 16);
    }
  }

  private static void measure(Operation operation, String mode, int batch, int fork,
                              String collector, int nativeBytes) {
    long deadline = System.nanoTime() + WARMUP_NANOS;
    int iteration = 0;
    while (System.nanoTime() < deadline) sink = operation.run(iteration++);

    var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!bean.isThreadAllocatedMemorySupported() || !bean.isCurrentThreadCpuTimeSupported()) {
      throw new IllegalStateException("현재 JVM은 할당/CPU 측정을 지원하지 않습니다.");
    }
    bean.setThreadAllocatedMemoryEnabled(true);
    bean.setThreadCpuTimeEnabled(true);
    long thread = Thread.currentThread().threadId();
    double[] samples = new double[200_000];
    int sampleCount = 0;
    long calls = 0;
    long blocks = 0;
    long checksum = 0;
    long gcCount = gcCount();
    long gcTime = gcTime();
    long allocated = bean.getThreadAllocatedBytes(thread);
    long cpu = bean.getCurrentThreadCpuTime();
    long started = System.nanoTime();
    while (System.nanoTime() - started < MEASURE_NANOS) {
      long sampleStarted = System.nanoTime();
      for (int i = 0; i < CALLS_PER_SAMPLE; i++) checksum ^= operation.run(iteration++);
      double blockMean = (System.nanoTime() - sampleStarted) / (double) CALLS_PER_SAMPLE;
      // 매 64번째 블록을 보관해 빠른 구현도 1초 동안 측정합니다.
      if (blocks++ % 64 == 0 && sampleCount < samples.length) samples[sampleCount++] = blockMean;
      calls += CALLS_PER_SAMPLE;
      sink = checksum;
    }
    long wall = System.nanoTime() - started;
    cpu = bean.getCurrentThreadCpuTime() - cpu;
    allocated = bean.getThreadAllocatedBytes(thread) - allocated;
    gcCount = gcCount() - gcCount;
    gcTime = gcTime() - gcTime;
    Arrays.sort(samples, 0, sampleCount);
    double p50 = samples[(sampleCount - 1) / 2];
    double p99 = samples[(int) Math.ceil(sampleCount * .99) - 1];
    System.out.printf("%s,%d,%s,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%d,%d,%d,%d%n",
        collector, fork, mode, batch, calls, wall, cpu, allocated, gcCount, gcTime,
        p50, p99, sampleCount, nativeBytes,
        ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), checksum);
  }

  private static long gcCount() {
    return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(bean -> Math.max(0, bean.getCollectionCount())).sum();
  }

  private static long gcTime() {
    return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum();
  }
}
