package com.titanexchange.bitcoin;

import com.titanexchange.trading.*;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "titan.bitcoin.collector-enabled", havingValue = "true")
public class BitcoinDepositConfiguration {
  @Bean
  BitcoinDepositWorker bitcoinDepositWorker(
      BitcoinRpc rpc,
      BitcoinDepositMapper mapper,
      TradingEngine engine,
      DataSource dataSource,
      DepositMapper identities,
      @Value("${titan.bitcoin.system-actor-id}") UUID actor,
      @Value("${titan.transfers.clearing-account-id}") UUID clearing,
      @Value("${titan.trading.engine-enabled:false}") boolean engineEnabled) {
    if (!engineEnabled || !identities.systemActor(actor) || !identities.clearingAccount(clearing))
      throw new IllegalArgumentException("Bitcoin 수집에는 거래 엔진·SYSTEM 주체·청산 계정이 필요합니다.");
    return new BitcoinDepositWorker(rpc, mapper, engine, dataSource, actor);
  }
}
