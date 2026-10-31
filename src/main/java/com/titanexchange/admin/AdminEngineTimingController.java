package com.titanexchange.admin;

import com.titanexchange.trading.TradingEngine;
import com.titanexchange.trading.TradingMetrics;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminEngineTimingController {
  private final TradingEngine engine;
  private final TradingMetrics metrics;

  public AdminEngineTimingController(TradingEngine engine, TradingMetrics metrics) {
    this.engine = engine;
    this.metrics = metrics;
  }

  public record Status(
      TradingEngine.State state, int queuedCommands, TradingMetrics.Snapshot timings) {}

  @GetMapping("/admin/engine/timings")
  public Status timings() {
    return new Status(engine.state(), engine.queuedCommands(), metrics.snapshot());
  }
}
