package com.titanexchange.admin;

import com.titanexchange.replay.OrderReplayService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminOrderReplayController {
  private final OrderReplayService replay;
  private final com.titanexchange.replay.MatchingReplayService matchingReplay;

  public AdminOrderReplayController(
      OrderReplayService replay, com.titanexchange.replay.MatchingReplayService matchingReplay) {
    this.matchingReplay = matchingReplay;
    this.replay = replay;
  }

  @GetMapping("/admin/matching-replay/chain")
  ResponseEntity<?> matchingChain(
      @org.springframework.web.bind.annotation.RequestParam long from,
      @org.springframework.web.bind.annotation.RequestParam long through) {
    if (from < 1 || through < from || through - from >= 100)
      return ResponseEntity.badRequest().body(Map.of("status", "MATCHING_REPLAY_RANGE_INVALID"));
    try {
      return ResponseEntity.ok(matchingReplay.compareChain(from, through));
    } catch (RuntimeException error) {
      return ResponseEntity.status(503).body(Map.of("status", "MATCHING_REPLAY_UNAVAILABLE"));
    }
  }

  @GetMapping("/admin/matching-replay/range")
  ResponseEntity<?> matchingRange(
      @org.springframework.web.bind.annotation.RequestParam long from,
      @org.springframework.web.bind.annotation.RequestParam long through) {
    if (from < 1 || through < from || through - from >= 100)
      return ResponseEntity.badRequest().body(Map.of("status", "MATCHING_REPLAY_RANGE_INVALID"));
    try {
      return ResponseEntity.ok(matchingReplay.compareRange(from, through));
    } catch (RuntimeException error) {
      return ResponseEntity.status(503).body(Map.of("status", "MATCHING_REPLAY_UNAVAILABLE"));
    }
  }

  @GetMapping("/admin/matching-replay/{sequence}")
  ResponseEntity<?> matching(@PathVariable long sequence) {
    if (sequence < 1)
      return ResponseEntity.badRequest().body(Map.of("status", "MATCHING_REPLAY_REQUEST_INVALID"));
    try {
      return ResponseEntity.ok(matchingReplay.compare(sequence));
    } catch (java.util.NoSuchElementException error) {
      return ResponseEntity.status(404).body(Map.of("status", "MATCHING_REPLAY_NOT_FOUND"));
    } catch (RuntimeException error) {
      return ResponseEntity.status(503).body(Map.of("status", "MATCHING_REPLAY_UNAVAILABLE"));
    }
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

  @GetMapping("/admin/order-replay/snapshots/{sequence}/compare")
  ResponseEntity<?> compareArchived(@PathVariable long sequence) {
    try {
      return ResponseEntity.ok(replay.compareArchived(sequence));
    } catch (IllegalArgumentException error) {
      return ResponseEntity.badRequest().body(Map.of("status", "REPLAY_REQUEST_INVALID"));
    } catch (IllegalStateException error) {
      if ("REPLAY_SNAPSHOT_NOT_FOUND".equals(error.getMessage()))
        return ResponseEntity.status(404).body(Map.of("status", "REPLAY_SNAPSHOT_NOT_FOUND"));
      return ResponseEntity.status(503).body(Map.of("status", "REPLAY_UNAVAILABLE"));
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }

  public record SnapshotRequest(UUID requestId, long expectedSequence, String reason) {}

  @GetMapping("/admin/order-replay/snapshots")
  ResponseEntity<?> history() {
    try {
      return ResponseEntity.ok(replay.history());
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }

  public record RestoreRequest(
      UUID requestId, Long sourceSequence, Long expectedSequence, String reason) {}

  @GetMapping("/admin/order-replay/restorations")
  ResponseEntity<?> restorations() {
    try {
      return ResponseEntity.ok(replay.restorations());
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }

  @PostMapping("/admin/order-replay/snapshot/restore")
  ResponseEntity<?> restore(@RequestBody RestoreRequest body, HttpServletRequest request) {
    if (body.requestId() == null
        || body.sourceSequence() == null
        || body.expectedSequence() == null)
      return ResponseEntity.badRequest().body(Map.of("status", "REPLAY_REQUEST_INVALID"));
    AdminAccess admin = (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
    try {
      return ResponseEntity.ok(
          replay.restoreSnapshot(
              UUID.fromString(admin.id()),
              body.requestId(),
              body.sourceSequence(),
              body.expectedSequence(),
              body.reason()));
    } catch (IllegalArgumentException error) {
      return ResponseEntity.badRequest().body(Map.of("status", "REPLAY_REQUEST_INVALID"));
    } catch (IllegalStateException error) {
      String code = error.getMessage();
      if ("REPLAY_SNAPSHOT_NOT_FOUND".equals(code))
        return ResponseEntity.status(404).body(Map.of("status", code));
      if (java.util.Set.of(
              "REPLAY_NOT_MATCHED",
              "REPLAY_STATE_CHANGED",
              "REPLAY_REQUEST_CONFLICT",
              "REPLAY_NOT_INITIALIZED")
          .contains(code)) return ResponseEntity.status(409).body(Map.of("status", code));
      return ResponseEntity.status(503).body(Map.of("status", "REPLAY_UNAVAILABLE"));
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }

  @PostMapping("/admin/order-replay/snapshot")
  ResponseEntity<?> replace(@RequestBody SnapshotRequest body, HttpServletRequest request) {
    if (body.requestId() == null)
      return ResponseEntity.badRequest().body(Map.of("status", "REPLAY_REQUEST_INVALID"));
    AdminAccess admin = (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
    try {
      return ResponseEntity.ok(
          replay.replaceSnapshot(
              UUID.fromString(admin.id()),
              body.requestId(),
              body.expectedSequence(),
              body.reason()));
    } catch (IllegalArgumentException error) {
      return ResponseEntity.badRequest().body(Map.of("status", "REPLAY_REQUEST_INVALID"));
    } catch (IllegalStateException error) {
      String code = error.getMessage();
      if (java.util.Set.of(
              "REPLAY_NOT_MATCHED",
              "REPLAY_STATE_CHANGED",
              "REPLAY_NOT_ADVANCED",
              "REPLAY_REQUEST_CONFLICT")
          .contains(code)) return ResponseEntity.status(409).body(Map.of("status", code));
      return ResponseEntity.status(503).body(Map.of("status", "REPLAY_UNAVAILABLE"));
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }
}
