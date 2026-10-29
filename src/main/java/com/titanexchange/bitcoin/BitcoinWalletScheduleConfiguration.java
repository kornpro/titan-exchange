package com.titanexchange.bitcoin;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "titan.bitcoin.wallet-check-enabled", havingValue = "true")
public class BitcoinWalletScheduleConfiguration {
  @Bean
  BitcoinWalletCheckSchedule bitcoinWalletCheckSchedule(
      BitcoinWalletCheckService checker,
      BitcoinWalletHistoryMapper mapper,
      DataSource dataSource,
      PlatformTransactionManager manager,
      @Value("${titan.bitcoin.wallet-check-interval-seconds:300}") int seconds) {
    return new BitcoinWalletCheckSchedule(checker, mapper, dataSource, manager, seconds);
  }
}
