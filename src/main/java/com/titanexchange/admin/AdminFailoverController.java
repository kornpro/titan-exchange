package com.titanexchange.admin;

import com.titanexchange.trading.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminFailoverController {
  private final ObjectProvider<EngineFailoverCoordinator> coordinator;
  private final TradingEngine engine;

  public AdminFailoverController(
      ObjectProvider<EngineFailoverCoordinator> coordinator, TradingEngine engine) {
    this.coordinator = coordinator;
    this.engine = engine;
  }

  public record Status(
      boolean enabled, TradingEngine.Ownership engine, EngineFailoverCoordinator.Status failover) {}

  @GetMapping("/admin/engine/failover")
  Status status() {
    var active = coordinator.getIfAvailable();
    return new Status(active != null, engine.ownership(), active == null ? null : active.status());
  }
}
