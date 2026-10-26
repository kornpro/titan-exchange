package com.titanexchange.alert;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** 요청 스레드는 메모리 상태만 갱신합니다. DB 저장과 외부 전송은 스케줄러가 담당합니다. */
public final class JwksFailureMonitor {
  private final Clock clock;
  private Instant windowStart;
  private Instant nextAlertAt = Instant.MIN;
  private int failures;
  private UUID pending;

  public JwksFailureMonitor(Clock clock) {
    this.clock = clock;
  }

  public synchronized void succeeded() {
    failures = 0;
    windowStart = null;
    // 이미 감지한 장애는 성공 응답이 와도 삭제하지 않습니다.
  }

  public synchronized void failed() {
    Instant now = clock.instant();
    if (windowStart == null || !now.isBefore(windowStart.plusSeconds(60))) {
      windowStart = now;
      failures = 0;
    }
    failures = Math.min(failures + 1, 3);
    if (failures == 3 && pending == null && !now.isBefore(nextAlertAt)) {
      pending = UUID.randomUUID();
      nextAlertAt = now.plus(Duration.ofMinutes(5));
      failures = 0;
      windowStart = null;
    }
  }

  public synchronized UUID pending() {
    return pending;
  }

  public synchronized void stored(UUID id) {
    if (id.equals(pending)) pending = null;
  }
}
