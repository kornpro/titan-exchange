package com.titanexchange.ramp;

import java.math.BigDecimal;
import java.time.Instant;

/** 한 금융 트랜잭션 안에서 계산할 변경값. SQL 저장 전 원장과 함께 검증합니다. */
public final class RampState {
  public String status, phase, checkStatus, fundingProvider, transferProvider;
  public BigDecimal funded, paid, refunded, inputReserved, outputReserved, liquidityReserved;
  public Instant fundingDueAt, fundedAt, completedAt;
  public boolean traded;
  public int attempts;

  public RampState(RampRow r) {
    status = r.status();
    phase = r.phase();
    checkStatus = r.checkStatus();
    funded = r.funded();
    paid = r.paid();
    refunded = r.refunded();
    inputReserved = r.inputReserved();
    outputReserved = r.outputReserved();
    liquidityReserved = r.liquidityReserved();
    fundingDueAt = r.fundingDueAt();
    fundedAt = r.fundedAt();
    completedAt = r.completedAt();
    fundingProvider = r.fundingProvider();
    transferProvider = r.transferProvider();
    traded = r.traded();
    attempts = r.attempts();
  }
}
