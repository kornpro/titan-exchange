package com.titanexchange.common;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PollingWorkersTest {
  @Test
  void refusesRestartUntilTimedOutWorkersActuallyFinish() throws Exception {
    var entered = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    var workers = new PollingWorkers("blocked", 2, () -> {
      entered.countDown();
      boolean finished = false;
      while (!finished) {
        try {
          release.await();
          finished = true;
        } catch (InterruptedException ignored) {
          // 외부 호출이 interrupt를 무시하는 상황을 재현합니다.
        }
      }
      return false;
    }, LoggerFactory.getLogger(getClass()), Duration.ofMillis(1), Duration.ofMillis(100));
    try {
      workers.start();
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      assertThrows(IllegalStateException.class, workers::stop);
      assertThrows(IllegalStateException.class, workers::start);
    } finally {
      release.countDown();
      // 남은 작업이 실제로 끝날 때까지 제한된 시간 동안 정리를 확인합니다.
      for (int attempt = 0; attempt < 20; attempt++) {
        try { workers.stop(); break; }
        catch (IllegalStateException error) {
          if (attempt == 19) throw error;
        }
      }
    }
  }

  @Test
  void invalidSettingsFailBeforeStartingAnyThread() {
    assertThrows(IllegalArgumentException.class, () -> new PollingWorkers(
        "test", 1, () -> false, LoggerFactory.getLogger(getClass()),
        Duration.ZERO, Duration.ofSeconds(1)));
    assertThrows(IllegalArgumentException.class, () -> new PollingWorkers(
        "", 1, () -> false, LoggerFactory.getLogger(getClass())));
  }
}
