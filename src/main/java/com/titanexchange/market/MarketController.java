package com.titanexchange.market;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MarketController {
  private final MarketQueryService service;

  public MarketController(MarketQueryService service) {
    this.service = service;
  }

  @GetMapping("/v1/markets")
  public MarketPage findPage(
      @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int size) {
    return service.findPage(cursor, size);
  }
}
