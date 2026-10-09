package com.titanexchange.api;

import org.springframework.http.HttpStatus;

final class OrderApiException extends RuntimeException {
  final HttpStatus status;
  final String code;
  final String requestId;

  OrderApiException(HttpStatus status, String code, String requestId) {
    super(code);
    this.status = status;
    this.code = code;
    this.requestId = requestId;
  }
}
