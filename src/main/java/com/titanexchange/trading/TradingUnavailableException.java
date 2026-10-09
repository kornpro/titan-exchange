package com.titanexchange.trading;

public final class TradingUnavailableException extends IllegalStateException {
  TradingUnavailableException(String code) {
    super(code);
  }
}
