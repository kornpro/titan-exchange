package com.titanexchange.admin;

import com.titanexchange.replay.FinancialArchiveService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "titan.admin.enabled", havingValue = "true")
public class AdminFinancialArchiveController {
  private final FinancialArchiveService service;

  public AdminFinancialArchiveController(FinancialArchiveService service) {
    this.service = service;
  }

  public record Request(UUID requestId, UUID archiveId, Long expectedSequence, String reason) {}

  @GetMapping("/admin/financial-replay/archives")
  Object history() {
    return service.history();
  }

  @PostMapping("/admin/financial-replay/archives/{action}")
  ResponseEntity<?> action(
      @PathVariable String action, @RequestBody Request body, HttpServletRequest request) {
    if (body.expectedSequence() == null)
      return ResponseEntity.badRequest().body(Map.of("status", "FINANCIAL_REQUEST_INVALID"));
    UUID admin =
        UUID.fromString(
            ((AdminAccess) request.getAttribute(AdminAuthorization.REQUEST_ATTRIBUTE)).id());
    try {
      Object result =
          switch (action) {
            case "rotate" ->
                service.rotate(admin, body.requestId(), body.expectedSequence(), body.reason());
            case "prune" ->
                service.prune(
                    admin,
                    body.requestId(),
                    body.archiveId(),
                    body.expectedSequence(),
                    body.reason());
            case "recover" ->
                service.recoverCheckpoint(
                    admin,
                    body.requestId(),
                    body.archiveId(),
                    body.expectedSequence(),
                    body.reason());
            default -> throw new IllegalArgumentException("FINANCIAL_REQUEST_INVALID");
          };
      return ResponseEntity.ok(result);
    } catch (IllegalArgumentException error) {
      return ResponseEntity.badRequest().body(Map.of("status", "FINANCIAL_REQUEST_INVALID"));
    } catch (IllegalStateException error) {
      return ResponseEntity.status(409).body(Map.of("status", "FINANCIAL_ARCHIVE_NOT_APPLIED"));
    } catch (org.springframework.dao.DataAccessException error) {
      return ResponseEntity.status(503).body(Map.of("status", "DATABASE_UNAVAILABLE"));
    }
  }
}
