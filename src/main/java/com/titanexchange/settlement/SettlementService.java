package com.titanexchange.settlement;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.trading.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class SettlementService {
  private final SettlementMapper mapper;
  private final TradingEngine engine;
  private final DepositMapper assets;
  private final JsonMapper json = JsonSupport.mapper();

  public SettlementService(SettlementMapper mapper, TradingEngine engine, DepositMapper assets) {
    this.mapper = mapper;
    this.engine = engine;
    this.assets = assets;
  }

  public UUID adminActor(UUID admin) {
    String actor = mapper.adminActor(admin);
    if (actor == null || !mapper.authorized(admin, UUID.fromString(actor)))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "SETTLEMENT_MANAGE_REQUIRED");
    return UUID.fromString(actor);
  }

  public record Policy(
      UUID partner,
      String asset,
      String beneficiary,
      String fee,
      String minimum,
      String maximum,
      String zone,
      String cutoff,
      boolean enabled,
      String reason) {}

  @Transactional
  public void configure(UUID admin, Policy p) {
    adminActor(admin);
    if (p.reason() == null
        || p.reason().isBlank()
        || p.reason().length() > 300
        || p.beneficiary() == null
        || !p.beneficiary().matches("sim-[a-z0-9-]{1,90}"))
      throw new IllegalArgumentException("모의 수취인과 변경 사유가 필요합니다.");
    if (p.partner() == null || mapper.actor(p.partner()) == null)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "PARTNER_NOT_FOUND");
    Integer scale = assets.assetScale(p.asset());
    var fee = SettlementProcessor.decimal(p.fee());
    var min = SettlementProcessor.decimal(p.minimum());
    var max = SettlementProcessor.decimal(p.maximum());
    if (scale == null
        || min.signum() <= 0
        || max.compareTo(min) < 0
        || fee.scale() > scale
        || min.scale() > scale
        || max.scale() > scale
        || max.add(fee).precision() - max.add(fee).scale() > 20)
      throw new IllegalArgumentException("정산 금액·소수 자릿수를 확인하세요.");
    ZoneId zone;
    LocalTime cutoff;
    try {
      zone = ZoneId.of(p.zone());
      cutoff = LocalTime.parse(p.cutoff());
    } catch (DateTimeException | NullPointerException invalid) {
      throw new IllegalArgumentException("시간대와 마감 시각을 확인하세요.");
    }
    if (cutoff.getNano() != 0) throw new IllegalArgumentException("마감 시각은 초 단위입니다.");
    mapper.configure(
        p.partner(), p.asset(), p.beneficiary(), fee, min, max, zone.getId(), cutoff, p.enabled());
    mapper.audit(p.partner(), null, admin, "POLICY", p.reason(), json.writeValueAsString(p));
  }

  public ResponseEntity<?> submit(SettlementTask task) {
    try {
      return ResponseEntity.ok(engine.submit(task).await(Duration.ofSeconds(2)));
    } catch (TimeoutException e) {
      return ResponseEntity.accepted()
          .body(Map.of("code", "RESULT_PENDING", "requestId", task.requestId()));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "RESULT_UNKNOWN");
    } catch (ExecutionException e) {
      if (e.getCause() instanceof OrderRequestException) {
        String code = e.getCause().getMessage();
        throw new ResponseStatusException(
            code.equals("SETTLEMENT_NOT_FOUND") ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT, code);
      }
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "RESULT_UNKNOWN");
    }
  }

  public Map<String, Object> list(
      UUID partner, LocalDate from, LocalDate to, UUID after, int size) {
    if (from == null
        || to == null
        || !to.isAfter(from)
        || java.time.temporal.ChronoUnit.DAYS.between(from, to) > 31
        || size < 1
        || size > 200) throw new IllegalArgumentException("조회는 1~31일, 페이지는 1~200건입니다.");
    if (after != null) detail(after, partner);
    var rows = mapper.list(partner, from, to, after, size + 1);
    boolean next = rows.size() > size;
    var items = rows.subList(0, Math.min(size, rows.size())).stream().map(json::readTree).toList();
    return Map.of(
        "items",
        items,
        "hasNext",
        next,
        "nextCursor",
        next ? items.getLast().get("id").asString() : "");
  }

  public Object result(UUID actor, String request) {
    if (request == null || request.isBlank() || request.length() > 128)
      throw new IllegalArgumentException("요청 번호 오류");
    String result = mapper.result(actor, request);
    if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "RESULT_NOT_FOUND");
    return json.readTree(result);
  }

  public Object detail(UUID id, UUID partner) {
    String row = mapper.detail(id, partner);
    if (row == null)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SETTLEMENT_NOT_FOUND");
    return json.readTree(row);
  }

  public Map<String, Object> checks(UUID id, UUID partner, long after) {
    detail(id, partner);
    if (after < 0) throw new IllegalArgumentException("잘못된 커서");
    var rows = mapper.checks(id, after);
    boolean next = rows.size() > 50;
    var items = rows.subList(0, Math.min(50, rows.size())).stream().map(json::readTree).toList();
    return Map.of(
        "items",
        items,
        "hasNext",
        next,
        "nextCursor",
        next ? items.getLast().get("id").asLong() : 0);
  }
}
