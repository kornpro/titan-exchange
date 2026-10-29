package com.titanexchange.bitcoin;

import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name = "titan.bitcoin.enabled", havingValue = "true")
public class BitcoinConfiguration {
  @Bean
  BitcoinRpc bitcoinRpc(
      @Value("${titan.bitcoin.rpc-url}") String url,
      @Value("${titan.bitcoin.cookie-file}") String cookie) {
    if (cookie.isBlank()) throw new IllegalArgumentException("Bitcoin RPC cookie 경로가 필요합니다.");
    return new BitcoinRpc(url, Path.of(cookie));
  }

  @Bean
  BitcoinWalletCheckService bitcoinWalletCheck(
      BitcoinRpc rpc,
      BitcoinWalletCheckMapper mapper,
      @Value("${titan.transfers.clearing-account-id:}") String clearing,
      @Value("${titan.bitcoin.opening-wallet-balance:}") String opening) {
    return new BitcoinWalletCheckService(rpc, mapper, clearing, opening);
  }

  @Bean
  BitcoinAddressService bitcoinAddresses(BitcoinAddressMapper mapper, BitcoinRpc rpc) {
    return new BitcoinAddressService(mapper, rpc);
  }
}
