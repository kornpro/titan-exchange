package com.titanexchange.deposit;

import com.titanexchange.trading.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "titan.deposit.simulator-enabled", havingValue = "true")
public class SimulatedDepositConfiguration {
  @Bean
  SimulatedDepositWorker simulatedDepositWorker(
      SimulatedDepositMapper mapper,
      TradingEngine engine,
      DepositMapper identities,
      @Value("${titan.deposit.system-actor-id}") UUID actor,
      @Value("${titan.transfers.clearing-account-id}") UUID clearing,
      @Value("${titan.trading.engine-enabled:false}") boolean engineEnabled) {
    if (!engineEnabled || !identities.systemActor(actor) || !identities.clearingAccount(clearing))
      throw new IllegalArgumentException("활성 SYSTEM 주체·청산 계정과 거래 엔진이 필요합니다.");
    return new SimulatedDepositWorker(mapper, engine, actor);
  }
}
