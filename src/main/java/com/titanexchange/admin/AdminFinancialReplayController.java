package com.titanexchange.admin;

import com.titanexchange.replay.BalanceDecisionService;
import com.titanexchange.replay.FinancialReplayService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminFinancialReplayController {
  private final FinancialReplayService financial;
  private final BalanceDecisionService decisions;

  public AdminFinancialReplayController(
      FinancialReplayService financial, BalanceDecisionService decisions) {
    this.financial = financial;
    this.decisions = decisions;
  }

  @GetMapping("/admin/financial-replay")
  ResponseEntity<?> compare() {
    return execute(financial::compare);
  }

  @GetMapping("/admin/financial-replay/history")
  ResponseEntity<?> history() {
    return execute(financial::history);
  }

  @GetMapping("/admin/balance-decision/{sequence}")
  ResponseEntity<?> decision(@PathVariable long sequence) {
    return execute(() -> decisions.compare(sequence));
  }

  public record CheckpointRequest(String reason) {}

  public record RestoreRequest(UUID requestId, Long expectedSequence, String reason) {}

  @PostMapping("/admin/financial-replay/checkpoint")
  ResponseEntity<?> checkpoint(@RequestBody CheckpointRequest body, HttpServletRequest request) {
    return execute(() -> Map.of("sequence", financial.initialize(admin(request), body.reason())));
  }

  @PostMapping("/admin/financial-replay/restore")
  ResponseEntity<?> restore(@RequestBody RestoreRequest body, HttpServletRequest request) {
    if (body.expectedSequence() == null)
      return ResponseEntity.badRequest().body(Map.of("status", "FINANCIAL_REQUEST_INVALID"));
    return execute(
        () ->
            financial.restore(
                admin(request), body.requestId(), body.expectedSequence(), body.reason()));
  }

  private UUID admin(HttpServletRequest request) {
    AdminAccess access = (AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE);
    return UUID.fromString(access.id());
  }

  private ResponseEntity<?> execute(Supplier<?> action) {
    try {
      return ResponseEntity.ok(action.get());
    } catch (IllegalArgumentException error) {
      return ResponseEntity.badRequest().body(Map.of("status", "FINANCIAL_REQUEST_INVALID"));
    } catch (NoSuchElementException error) {
      return ResponseEntity.status(404).body(Map.of("status", "BALANCE_DECISION_NOT_RECORDED"));
    } catch (IllegalStateException error) {
      String code = error.getMessage();
      if (java.util.Set.of(
              "FINANCIAL_NOT_INITIALIZED",
              "FINANCIAL_ENGINE_RUNNING",
              "FINANCIAL_STATE_CHANGED",
              "FINANCIAL_REQUEST_CONFLICT",
              "FINANCIAL_SOURCE_MISMATCH")
          .contains(code)) return ResponseEntity.status(409).body(Map.of("status", code));
      return ResponseEntity.status(503).body(Map.of("status", "FINANCIAL_REPLAY_UNAVAILABLE"));
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }
}
