package com.titanexchange.withdrawal;

import com.titanexchange.bitcoin.*;
import com.titanexchange.trading.DepositMapper;
import com.titanexchange.trading.TradingEngine;
import com.titanexchange.trading.TradingMapper;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@ConditionalOnExpression(
    "${titan.withdrawal.simulator-enabled:false} or ${titan.bitcoin.withdrawal-enabled:false}")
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
      SimulatedWallet simulator,
      ObjectProvider<BitcoinRpc> bitcoinRpc,
      BitcoinWithdrawalMapper bitcoinMapper,
      com.titanexchange.trading.BitcoinMiningFeeWriter miningFees,
      PlatformTransactionManager manager,
      @Value("${titan.withdrawal.simulator-enabled:false}") boolean simulatorEnabled,
      @Value("${titan.bitcoin.withdrawal-enabled:false}") boolean bitcoinEnabled,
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
    if (bitcoinEnabled) miningFees.validateConfiguration();
    BitcoinWallet bitcoin =
        bitcoinEnabled
            ? new BitcoinWallet(bitcoinRpc.getObject(), bitcoinMapper, mapper, manager)
            : null;
    WalletGateway wallet = new NetworkWallet(simulatorEnabled ? simulator : null, bitcoin);
    var worker = new WithdrawalWorker(engine, mapper, wallet, actor);
    worker.enableNetworks(simulatorEnabled, bitcoinEnabled);
    return worker;
  }
}
