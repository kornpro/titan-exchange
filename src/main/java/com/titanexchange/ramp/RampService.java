package com.titanexchange.ramp;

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
public class RampService {
  private final RampMapper mapper;
  private final TradingMapper trading;
  private final TradingEngine engine;
  private final JsonMapper json = JsonSupport.mapper();

  public RampService(RampMapper mapper, TradingMapper trading, TradingEngine engine) {
    this.mapper = mapper;
    this.trading = trading;
    this.engine = engine;
  }

  public record Policy(
      UUID partner,
      UUID market,
      UUID liquidity,
      String price,
      String fee,
      String minimum,
      String maximum,
      int quoteSeconds,
      int fundingSeconds,
      String source,
      String beneficiary,
      boolean approved,
      boolean enabled,
      String reason) {}

  public UUID adminActor(UUID admin) {
    String value = mapper.adminActor(admin);
    UUID actor = value == null ? null : UUID.fromString(value);
    if (actor == null || !mapper.authorized(admin, actor))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "RAMP_MANAGE_REQUIRED");
    return actor;
  }

  @Transactional
  public void configure(UUID admin, Policy p) {
    adminActor(admin);
    if (p.partner() == null || mapper.actor(p.partner()) == null)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "PARTNER_NOT_FOUND");
    var market = p.market() == null ? null : trading.findMarket(p.market());
    if (market == null || p.liquidity() == null || !mapper.liquidity(p.liquidity()))
      throw new IllegalArgumentException("시장과 활성 공급자 계정이 필요합니다.");
    var customer = trading.findCustomer(UUID.fromString(mapper.actor(p.partner())));
    if (customer != null && customer.id().equals(p.liquidity()))
      throw new IllegalArgumentException("회사와 공급자 계정은 달라야 합니다.");
    var price = SettlementProcessor.decimal(p.price());
    var fee = SettlementProcessor.decimal(p.fee());
    var min = SettlementProcessor.decimal(p.minimum());
    var max = SettlementProcessor.decimal(p.maximum());
    for (var value : List.of(price, fee, min, max))
      if (value.scale() > market.quoteDecimalPlaces() || value.precision() - value.scale() > 20)
        throw new IllegalArgumentException("금액 범위/자산 소수 자릿수 오류");
    if (price.signum() <= 0
        || min.signum() <= 0
        || max.compareTo(min) < 0
        || fee.compareTo(min) >= 0
        || p.quoteSeconds() < 10
        || p.quoteSeconds() > 300
        || p.fundingSeconds() < 30
        || p.fundingSeconds() > 900) throw new IllegalArgumentException("가격·수수료·한도·유효 시간을 확인하세요.");
    if (p.source() == null
        || !p.source().matches("sim-[a-z0-9-]{1,90}")
        || p.beneficiary() == null
        || !p.beneficiary().matches("sim-[a-z0-9-]{1,90}")
        || p.reason() == null
        || p.reason().isBlank()
        || p.reason().length() > 300) throw new IllegalArgumentException("모의 입금처/수취처와 사유가 필요합니다.");
    mapper.policy(p);
    mapper.audit(admin, p.partner(), null, "POLICY", p.reason(), json.writeValueAsString(p));
  }

  public ResponseEntity<?> submit(RampTask task) {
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
            code.equals("RAMP_NOT_FOUND") ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT, code);
      }
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "RESULT_UNKNOWN");
    }
  }

  public Object detail(UUID id, UUID partner) {
    String row = mapper.detail(id, partner);
    if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "RAMP_NOT_FOUND");
    return json.readTree(row);
  }

  public Map<String, Object> list(UUID partner, Instant from, Instant to, UUID after, int size) {
    if (from == null
        || to == null
        || !to.isAfter(from)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0
        || size < 1
        || size > 200) throw new IllegalArgumentException("조회 기간은 31일 이하, 페이지는 1~200건입니다.");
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

  public Map<String, Object> checks(UUID id, UUID partner, long after) {
    detail(id, partner);
    if (after < 0) throw new IllegalArgumentException("커서 오류");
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

  public Object result(UUID actor, String request) {
    if (request == null || request.isBlank() || request.length() > 128)
      throw new IllegalArgumentException("요청 번호 오류");
    var command = trading.findCommand(actor, request);
    if (command == null)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "RESULT_NOT_FOUND");
    return json.readTree(command.responseBody());
  }
}
