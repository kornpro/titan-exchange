package com.titanexchange.market;

import java.util.List;

public record MarketPage(List<MarketSummary> items, String nextCursor, boolean hasNext) {}
