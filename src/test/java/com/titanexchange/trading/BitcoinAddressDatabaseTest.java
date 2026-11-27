package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.bitcoin.*;
import java.nio.file.Path;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 Bitcoin Core와 격리 PostgreSQL을 함께 사용합니다. */
@EnabledIfEnvironmentVariable(named = "TEST_BITCOIN_COOKIE", matches = ".+")
class BitcoinAddressDatabaseTest extends TradingDatabaseSupport {
  @Autowired BitcoinAddressMapper addresses;

  @Test
  void realWalletAddressSurvivesRollbackAndConcurrentRequests() throws Exception {
    sql.execute("INSERT INTO exchange.assets VALUES ('RBTC',8,TRUE)");
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('BITCOIN_REGTEST',TRUE) ON"
            + " CONFLICT(code) DO UPDATE SET enabled=TRUE");
    var rpc =
        new BitcoinRpc(
            System.getenv().getOrDefault(
                "TEST_BITCOIN_ADDRESS_URL", "http://127.0.0.1:18453/wallet/titan-regtest"),
            Path.of(System.getenv("TEST_BITCOIN_COOKIE")));
    var service = new BitcoinAddressService(addresses, rpc);
    var transaction = new TransactionTemplate(transactionManager);
    transaction.setTimeout(25);
    assertThat(rpc.status().chain()).isEqualTo("regtest");
    var rolledBack =
        transaction.execute(
            status -> {
              var address = service.issue(BUYER_ACTOR);
              status.setRollbackOnly();
              return address;
            });
    assertThat(addresses.find(BUYER)).isNull();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = executor.submit(() -> transaction.execute(status -> service.issue(BUYER_ACTOR)));
      var second = executor.submit(() -> transaction.execute(status -> service.issue(BUYER_ACTOR)));
      assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(rolledBack);
      assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(rolledBack);
    }
    java.nio.file.Files.writeString(
        Path.of(System.getenv("TEST_BITCOIN_ADDRESS_OUTPUT")), rolledBack.address());
    var seller = transaction.execute(status -> service.issue(SELLER_ACTOR));
    assertThat(seller.address()).isNotEqualTo(rolledBack.address());
    assertThat(rolledBack.address()).startsWith("bcrt1");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.deposit_addresses WHERE"
                    + " network_code='BITCOIN_REGTEST'",
                Integer.class))
        .isEqualTo(2);
    sql.update("UPDATE exchange.deposit_addresses SET enabled=FALSE WHERE account_id=?", BUYER);
    assertThatThrownBy(() -> transaction.execute(status -> service.issue(BUYER_ACTOR)))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  }
}
