package com.titanexchange.market;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MarketSnapshotService {
  public record Snapshot(
      MarketSummary market,
      List<MarketSnapshotMapper.Level> bids,
      List<MarketSnapshotMapper.Level> asks,
      List<MarketSnapshotMapper.Tick> trades,
      Instant observedAt,
      long sequence) {
    public Snapshot {
      bids = List.copyOf(bids);
      asks = List.copyOf(asks);
      trades = List.copyOf(trades);
    }
  }

  private final MarketSnapshotMapper mapper;

  public MarketSnapshotService(MarketSnapshotMapper mapper) {
    this.mapper = mapper;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
  public Snapshot read(String symbol) {
    if (!symbol.matches("[A-Z0-9]{2,20}-[A-Z0-9]{2,20}"))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    Instant now = Instant.now();
    long sequence = mapper.sequence();
    var market = mapper.market(symbol);
    if (market == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return new Snapshot(
        market,
        mapper.levels(symbol, "BUY"),
        mapper.levels(symbol, "SELL"),
        mapper.trades(symbol, now.minus(1, ChronoUnit.DAYS)),
        now,
        sequence);
  }
}
