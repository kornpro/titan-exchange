package com.titanexchange.trading;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** 업무 순서와 무관한 관측용 시계입니다. UUID를 태그에 넣지 않아 지표 수가 늘지 않습니다. */
@Component
public class TradingMetrics {
  private final Timer queueWait;
  private final Timer transaction;
  private final Timer matching;
  private final Timer execution;

  public TradingMetrics(MeterRegistry registry) {
    queueWait = timer(registry, "queue.wait", "접수부터 실행까지의 대기 시간");
    transaction = timer(registry, "transaction", "거래 서비스 호출부터 커밋 또는 오류 반환까지");
    matching = timer(registry, "matching", "메모리 주문장 체결 계획 계산 시간");
    execution = timer(registry, "execution", "실행 시작부터 결과 확정까지, 오류 포함");
  }

  private static Timer timer(MeterRegistry registry, String stage, String description) {
    return Timer.builder("titan.trading." + stage).description(description).register(registry);
  }

  public record Timing(long count, double totalMillis, double meanMillis, double recentMaxMillis) {}

  public record Snapshot(Timing queueWait, Timing transaction, Timing matching, Timing execution) {}

  /** 실시간 통계이므로 네 구간의 읽기 시점은 조금씩 다릅니다. 최대값은 최근 시간창 기준입니다. */
  public Snapshot snapshot() {
    return new Snapshot(read(queueWait), read(transaction), read(matching), read(execution));
  }

  private static Timing read(Timer timer) {
    return new Timing(
        timer.count(),
        timer.totalTime(TimeUnit.MILLISECONDS),
        timer.mean(TimeUnit.MILLISECONDS),
        timer.max(TimeUnit.MILLISECONDS));
  }

  public void recordQueueWait(long started) {
    queueWait.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }

  public void recordTransaction(long started) {
    transaction.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }

  public void recordMatching(long started) {
    matching.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }

  public void recordExecution(long started) {
    execution.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }
}
