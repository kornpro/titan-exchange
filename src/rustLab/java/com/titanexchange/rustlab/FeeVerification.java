package com.titanexchange.rustlab;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

/** 실제 네이티브 라이브러리를 로딩하는 계약 검증. DB나 운영 자금에는 접근하지 않습니다. */
public final class FeeVerification {
  private static int comparisons;

  public static void main(String[] args) throws Exception {
    Path library = Path.of(args[0]);
    try (var rust = new RustFees(library, JavaFees.MAX_BATCH)) {
      long[] edges = {0, 1, 9999, 10000, 10001, Long.MAX_VALUE - 1, Long.MAX_VALUE};
      for (long rate : new long[] {0, 1, 17, 9999, 10000}) compare(rust, edges, rate);
      compare(rust, new long[0], 0);
      var random = new Random(7107);
      for (int trial = 0; trial < 2000; trial++) {
        long[] amounts = new long[random.nextInt(65)];
        for (int i = 0; i < amounts.length; i++) amounts[i] = random.nextLong() & Long.MAX_VALUE;
        compare(rust, amounts, random.nextInt(10001));
      }
      long[] maximum = new long[JavaFees.MAX_BATCH];
      Arrays.fill(maximum, Long.MAX_VALUE);
      compare(rust, maximum, 10000);
      long[] output = {77, 88};
      expect(IllegalArgumentException.class, () -> rust.calculate(new long[] {1, -1}, 1, output));
      check(Arrays.equals(output, new long[] {77, 88}), "오류 발생 시 출력 변경");
      expect(IllegalArgumentException.class, () -> rust.calculate(new long[] {1, 2}, -1, output));
      expect(IllegalArgumentException.class, () -> rust.calculate(new long[] {1, 2}, 10001, output));
      expect(IllegalArgumentException.class, () -> rust.calculate(null, 1, output));
      expect(IllegalArgumentException.class, () -> rust.calculate(output, 1, output));
      expect(IllegalArgumentException.class, () -> rust.calculate(new long[4097], 1, new long[4097]));
      expect(IllegalArgumentException.class, () -> rust.calculate(new long[1], 1, output));
      var workerFailure = new AtomicReference<Throwable>();
      Thread thread = new Thread(() -> {
        try {
          expect(IllegalStateException.class, () -> rust.calculate(new long[2], 1, output));
          expect(IllegalStateException.class, rust::close);
        } catch (Throwable error) {
          workerFailure.set(error);
        }
      });
      thread.start();
      thread.join();
      if (workerFailure.get() != null) throw new AssertionError(workerFailure.get());
      check(rust.echo(Long.MAX_VALUE) == Long.MAX_VALUE, "경계 호출 결과 불일치");
    }
    try (var small = new RustFees(library, 1)) {
      expect(IllegalArgumentException.class, () -> small.calculate(new long[2], 1, new long[2]));
    }
    var closed = new RustFees(library, 1);
    closed.close();
    closed.close();
    expect(IllegalStateException.class, () -> closed.calculate(new long[1], 1, new long[1]));
    expect(IllegalArgumentException.class, () -> new RustFees(library, 0));
    expect(IllegalArgumentException.class, () -> new RustFees(library.resolveSibling("missing-library"), 1));
    System.out.println("PASS: " + comparisons + " exact fee comparisons; bounds, ownership, close, load errors");
  }

  private static void compare(RustFees rust, long[] amounts, long rate) {
    long[] reference = new long[amounts.length];
    long[] optimized = new long[amounts.length];
    long[] nativeResult = new long[amounts.length];
    JavaFees.reference(amounts, rate, reference);
    JavaFees.optimized(amounts, rate, optimized);
    rust.calculate(amounts, rate, nativeResult);
    check(Arrays.equals(reference, optimized), "Java 정수 최적화 결과 불일치");
    check(Arrays.equals(reference, nativeResult), "Rust 결과 불일치");
    comparisons += amounts.length;
  }

  private static void expect(Class<? extends Throwable> type, Runnable operation) {
    try {
      operation.run();
    } catch (Throwable error) {
      if (type.isInstance(error)) return;
      throw new AssertionError("예상하지 않은 오류", error);
    }
    throw new AssertionError("필요한 오류가 발생하지 않음: " + type.getSimpleName());
  }

  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
