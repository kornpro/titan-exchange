package com.titanexchange.partner;

import com.titanexchange.admin.AdminAccess;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/partners")
@ConditionalOnProperty(name = "titan.partner.enabled", havingValue = "true")
public class PartnerAdminController {
  public record Create(
      String code, int limit, String callbackUrl, String callbackKeyId, String reason) {}

  public record Key(
      boolean read, boolean write, boolean settle, boolean ramp, int days, String reason) {}

  public record Change(Boolean enabled, String callbackKeyId, String reason) {}

  public record Reason(String reason) {}

  private final PartnerManagementService service;
  private final PartnerMapper mapper;

  public PartnerAdminController(PartnerManagementService service, PartnerMapper mapper) {
    this.service = service;
    this.mapper = mapper;
  }

  private UUID admin(AdminAccess access) {
    return UUID.fromString(access.id());
  }

  @GetMapping
  public Map<String, Object> list(
      @RequestParam(required = false) UUID after, @RequestParam(defaultValue = "50") int size) {
    if (size < 1 || size > 200) throw new IllegalArgumentException("size는 1~200입니다.");
    var rows = mapper.list(after, size + 1);
    boolean next = rows.size() > size;
    var items = rows.subList(0, Math.min(rows.size(), size));
    return Map.of("items", items, "nextCursor", next ? items.getLast().id() : "", "hasNext", next);
  }

  @PostMapping
  public PartnerManagementService.Created create(
      @RequestAttribute("adminAccess") AdminAccess access, @RequestBody Create body) {
    return service.create(
        admin(access),
        body.code(),
        body.limit(),
        body.callbackUrl(),
        body.callbackKeyId(),
        body.reason());
  }

  @PostMapping("/{id}/keys")
  public ResponseEntity<?> issue(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody Key body) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            service.issue(
                admin(access),
                id,
                body.read(),
                body.write(),
                body.settle(),
                body.ramp(),
                body.days(),
                body.reason()));
  }

  @PostMapping("/{id}/keys/{key}/revoke")
  public void revoke(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @PathVariable UUID key,
      @RequestBody Reason body) {
    service.revoke(admin(access), id, key, body.reason());
  }

  @PostMapping("/{id}/status")
  public void enabled(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody Change body) {
    if (body.enabled() == null) throw new IllegalArgumentException("enabled가 필요합니다.");
    service.enabled(admin(access), id, body.enabled(), body.reason());
  }

  @PostMapping("/{id}/callback-key")
  public void rotate(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @RequestBody Change body) {
    service.rotateCallback(admin(access), id, body.callbackKeyId(), body.reason());
  }

  @PostMapping("/{id}/deliveries/{command}/retry")
  public void retry(
      @RequestAttribute("adminAccess") AdminAccess access,
      @PathVariable UUID id,
      @PathVariable UUID command,
      @RequestBody Reason body) {
    service.retry(admin(access), id, command, body.reason());
  }
}
