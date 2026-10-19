package com.titanexchange.reconciliation;

import java.time.Instant;
import tools.jackson.databind.json.JsonMapper;

public record TransferBatchResult(
    String batchId,
    String transferId,
    Instant targetCreatedAt,
    String outcome,
    Instant checkedAt,
    String report,
    String errorCode,
    String uuid) {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public TransferCheck result() {
    return report == null ? null : JSON.readValue(report, TransferCheck.class);
  }
}
