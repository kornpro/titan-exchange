package com.titanexchange.market;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MarketController {
  private final MarketQueryService service;

  public MarketController(MarketQueryService service, MarketSnapshotService snapshots) {
    this.service = service;
    this.snapshots = snapshots;
  }

  private final MarketSnapshotService snapshots;

  @GetMapping("/v1/markets/{symbol}/snapshot")
  public MarketSnapshotService.Snapshot snapshot(
      @org.springframework.web.bind.annotation.PathVariable String symbol,
      jakarta.servlet.http.HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
    return snapshots.read(symbol);
  }

  @GetMapping("/v1/markets")
  public MarketPage findPage(
      @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int size) {
    return service.findPage(cursor, size);
  }
}
