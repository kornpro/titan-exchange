package com.titanexchange.rustlab;

import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

/** 한 스레드가 소유하고 재사용하는 비교용 어댑터. 제품 Spring 구성에 등록하지 않습니다. */
public final class RustFees implements AutoCloseable {
  private final Thread owner = Thread.currentThread();
  private final Arena arena = Arena.ofConfined();
  private final int capacity;
  private final MemorySegment input;
  private final MemorySegment output;
  private final MethodHandle calculate;
  private final MethodHandle echo;
  private boolean closed;

  public RustFees(Path library, int capacity) {
    try {
      if (capacity < 1 || capacity > JavaFees.MAX_BATCH) {
        throw new IllegalArgumentException("버퍼 용량은 1~4096입니다.");
      }
      this.capacity = capacity;
      var symbols = SymbolLookup.libraryLookup(library.toAbsolutePath(), arena);
      var linker = Linker.nativeLinker();
      var version = linker.downcallHandle(
          symbols.find("titan_fee_abi_version").orElseThrow(), FunctionDescriptor.of(JAVA_INT));
      if ((int) version.invokeExact() != 1) throw new IllegalArgumentException("지원하지 않는 ABI");
      calculate = linker.downcallHandle(symbols.find("titan_fees").orElseThrow(),
          FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS));
      echo = linker.downcallHandle(symbols.find("titan_echo").orElseThrow(),
          FunctionDescriptor.of(JAVA_LONG, JAVA_LONG));
      input = arena.allocate(JAVA_LONG, capacity);
      output = arena.allocate(JAVA_LONG, capacity);
    } catch (Throwable error) {
      arena.close();
      throw failure(error);
    }
  }

  private void checkOwner() {
    if (Thread.currentThread() != owner) throw new IllegalStateException("생성한 스레드에서만 사용합니다.");
    if (closed) throw new IllegalStateException("이미 닫힌 Rust 버퍼입니다.");
  }

  public void calculate(long[] amounts, long rate, long[] fees) {
    checkOwner();
    JavaFees.validate(amounts, rate, fees);
    if (amounts.length > capacity) throw new IllegalArgumentException("버퍼 용량 초과");
    for (int i = 0; i < amounts.length; i++) input.setAtIndex(JAVA_LONG, i, amounts[i]);
    invoke(amounts.length, rate);
    // 성공했을 때만 Java 출력에 복사합니다.
    for (int i = 0; i < amounts.length; i++) fees[i] = output.getAtIndex(JAVA_LONG, i);
  }

  private void invoke(int count, long rate) {
    try {
      int status = (int) calculate.invokeExact(input, count, rate, output);
      if (status != 0) throw new IllegalStateException("Rust 오류 코드: " + status);
    } catch (Throwable error) {
      throw failure(error);
    }
  }

  public long echo(long value) {
    checkOwner();
    try {
      return (long) echo.invokeExact(value);
    } catch (Throwable error) {
      throw failure(error);
    }
  }

  private static RuntimeException failure(Throwable error) {
    if (error instanceof Error fatal) throw fatal;
    if (error instanceof RuntimeException runtime) return runtime;
    return new IllegalStateException("Rust 호출 실패", error);
  }

  @Override
  public void close() {
    if (Thread.currentThread() != owner) throw new IllegalStateException("소유 스레드에서 종료하세요.");
    if (!closed) {
      arena.close();
      closed = true;
    }
  }
}
