package com.titanexchange.admin;

import com.titanexchange.replay.OrderReplayService;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminOrderReplayController {
  private final OrderReplayService replay;

  public AdminOrderReplayController(OrderReplayService replay) {
    this.replay = replay;
  }

  @GetMapping("/admin/order-replay")
  ResponseEntity<?> compare() {
    try {
      return ResponseEntity.ok(replay.compare());
    } catch (IllegalStateException error) {
      return ResponseEntity.status(503).body(Map.of("status", "REPLAY_UNAVAILABLE"));
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }
}
