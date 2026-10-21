package com.titanexchange.trading;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/** 거래 접수 준비 상태입니다. 큐의 순간 포화나 시장별 영업 상태는 별도 정책입니다. */
@Component("tradingEngineHealthIndicator")
public class TradingEngineHealthIndicator implements HealthIndicator {
  private final TradingEngine engine;

  public TradingEngineHealthIndicator(TradingEngine engine) {
    this.engine = engine;
  }

  @Override
  public Health health() {
    if (engine.state() == TradingEngine.State.RUNNING) return Health.up().build();
    return Health.outOfService().build();
  }
}
