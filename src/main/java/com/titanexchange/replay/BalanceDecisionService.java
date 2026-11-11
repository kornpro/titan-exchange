package com.titanexchange.replay;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.matching.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class BalanceDecisionService {
  private final BalanceDecisionMapper mapper;
  private final boolean enabled;
  private final JsonMapper json = JsonSupport.mapper();

  public BalanceDecisionService(
      BalanceDecisionMapper mapper,
      @Value("${titan.trading.record-matching-replay:false}") boolean enabled) {
    this.mapper = mapper;
    this.enabled = enabled;
  }

  public record Decision(
      long sequence,
      LimitOrder order,
      MarketRules rules,
      BigDecimal available,
      BigDecimal required,
      boolean accepted) {}

  public record Result(
      String status, long sequence, BigDecimal available, BigDecimal required, boolean accepted) {}

  public void record(
      long sequence,
      UUID command,
      LimitOrder order,
      MarketRules rules,
      BigDecimal available,
      BigDecimal required,
      boolean accepted) {
    if (!enabled) return;
    String body =
        json.writeValueAsString(
            new Decision(sequence, order, rules, available, required, accepted));
    mapper.insert(sequence, command, body, ReplayHash.of(body));
  }

  public Result compare(long sequence) {
    if (sequence < 1) throw new IllegalArgumentException("REPLAY_REQUEST_INVALID");
    var entry = mapper.find(sequence);
    if (entry == null) throw new NoSuchElementException("BALANCE_DECISION_NOT_RECORDED");
    ReplayHash.verify(entry.body(), entry.checksum());
    Decision saved = json.readValue(entry.body(), Decision.class);
    if (saved.sequence() != sequence || saved.order().prioritySequence() != sequence)
      throw new IllegalStateException("REPLAY_SEQUENCE_INVALID");
    saved.rules().validateOrder(saved.order());
    BigDecimal required =
        OrderReservation.required(saved.order(), saved.order().originalQuantity(), saved.rules());
    boolean accepted = saved.available() != null && saved.available().compareTo(required) >= 0;
    boolean matches = accepted == saved.accepted() && required.compareTo(saved.required()) == 0;
    return new Result(
        matches ? "MATCH" : "MISMATCH", sequence, saved.available(), required, accepted);
  }
}
