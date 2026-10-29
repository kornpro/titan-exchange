package com.titanexchange.trading;

import static com.titanexchange.bitcoin.BitcoinWalletCheck.Status.*;
import static org.assertj.core.api.Assertions.*;

import com.titanexchange.bitcoin.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;

@EnabledIfEnvironmentVariable(named = "TEST_BITCOIN_DEPOSIT_DIR", matches = ".+")
class BitcoinWalletCheckDatabaseTest extends TradingDatabaseSupport {
  @Autowired BitcoinWalletCheckMapper mapper;
  @Autowired BitcoinDepositMapper scanner;

  @Test
  void actualWalletFundingAndLedgerDifferenceAreVisible() throws Exception {
    UUID clearing = uuid(80);
    sql.execute("INSERT INTO exchange.assets VALUES ('RBTC',8,TRUE)");
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        clearing);
    var rpc =
        new BitcoinRpc(
            System.getenv("TEST_BITCOIN_DEPOSIT_URL"),
            Path.of(System.getenv("TEST_BITCOIN_DEPOSIT_DIR"), "regtest/.cookie"));
    cli("createwallet", "check-miner");
    String miner = cli("-rpcwallet=check-miner", "getnewaddress");
    cli("generatetoaddress", "101", miner);
    String recipient = cli("-rpcwallet=titan-test", "getnewaddress");
    cli("-rpcwallet=check-miner", "sendtoaddress", recipient, "1");
    var checker = new BitcoinWalletCheckService(rpc, mapper, clearing.toString(), "1");
    assertThat(checker.check().status()).isEqualTo(IN_PROGRESS);
    cli("generatetoaddress", "3", miner);
    assertThat(checker.check().status())
        .isEqualTo(IN_PROGRESS); // scanner has not reached this block
    scanner.advance(rpc.currentTip());
    assertThat(rpc.walletBalance().total()).isEqualByComparingTo("1");
    assertThat(checker.check().status()).isEqualTo(MATCH);
    assertThat(new BitcoinWalletCheckService(rpc, mapper, clearing.toString(), "").check().status())
        .isEqualTo(BASELINE_REQUIRED);
    // DB-only fault injection: the node has not received the extra amount reflected in clearing.
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available) VALUES"
            + " (?,'EXTERNAL_CLEARING','RBTC',-0.25)",
        clearing);
    var mismatch = checker.check();
    assertThat(mismatch.status()).isEqualTo(MISMATCH);
    assertThat(mismatch.expected()).isEqualByComparingTo("1.25");
    assertThat(mismatch.difference()).isEqualByComparingTo("-0.25");
    // The checker must not fix a balance to make its own result pass.
    balance(clearing, "RBTC", "-0.25", "0");
  }

  private String cli(String... args) throws Exception {
    var command =
        new ArrayList<String>(
            List.of(
                System.getenv("TEST_BITCOIN_CLI"),
                "-regtest",
                "-datadir=" + System.getenv("TEST_BITCOIN_DEPOSIT_DIR"),
                "-rpcport=" + System.getenv("TEST_BITCOIN_DEPOSIT_PORT")));
    command.addAll(List.of(args));
    var process = new ProcessBuilder(command).redirectErrorStream(true).start();
    if (!process.waitFor(20, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new IllegalStateException("regtest CLI timeout");
    }
    String result =
        new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
            .trim();
    if (process.exitValue() != 0) throw new IllegalStateException("regtest CLI failed");
    return result;
  }
}
