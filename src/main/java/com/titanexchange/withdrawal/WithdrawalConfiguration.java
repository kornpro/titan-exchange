package com.titanexchange.withdrawal;

import com.titanexchange.trading.DepositMapper;
import com.titanexchange.trading.TradingEngine;
import com.titanexchange.trading.TradingMapper;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@ConditionalOnProperty(name = "titan.withdrawal.simulator-enabled", havingValue = "true")
public class WithdrawalConfiguration {
  @Bean
  SimulatedWallet simulatedWallet(
      SimulatedWalletMapper mapper, PlatformTransactionManager manager) {
    return new SimulatedWallet(mapper, manager);
  }

  @Bean
  WithdrawalWorker withdrawalWorker(
      TradingEngine engine,
      WithdrawalTransferMapper mapper,
      SimulatedWallet wallet,
      DepositMapper identities,
      TradingMapper trading,
      @Value("${titan.trading.engine-enabled:false}") boolean engineEnabled,
      @Value("${titan.withdrawal.system-actor-id}") UUID actor,
      @Value("${titan.transfers.clearing-account-id}") UUID clearing,
      @Value("${titan.trading.fee-account-id}") UUID fee) {
    if (!engineEnabled
        || !identities.systemActor(actor)
        || !identities.clearingAccount(clearing)
        || !trading.isFeeAccount(fee))
      throw new IllegalArgumentException("활성 SYSTEM 주체·청산·수수료 계정이 필요합니다.");
    return new WithdrawalWorker(engine, mapper, wallet, actor);
  }
}
