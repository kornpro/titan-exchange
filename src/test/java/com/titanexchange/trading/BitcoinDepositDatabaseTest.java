package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.bitcoin.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfEnvironmentVariable(named = "TEST_BITCOIN_DEPOSIT_DIR", matches = ".+")
@TestPropertySource(
    properties = "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050")
class BitcoinDepositDatabaseTest extends TradingDatabaseSupport {
  @Autowired BitcoinDepositMapper scanner;
  private final JsonMapper json = JsonMapper.builder().build();
  private static final UUID SYSTEM = uuid(90);
  private static final UUID CLEARING = uuid(80);

  @Test
  void realPaymentCreditsOnceAndReorgRequiresReview() throws Exception {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',TRUE) ON CONFLICT DO"
            + " NOTHING");
    sql.execute("INSERT INTO exchange.assets VALUES ('RBTC',8,TRUE)");
    sql.execute("UPDATE exchange.transfer_networks SET enabled=TRUE WHERE code='BITCOIN_REGTEST'");
    sql.execute("UPDATE exchange.bitcoin_scan_position SET block_hash='' WHERE id=1");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('RBTC','BITCOIN_REGTEST',1,3,3,0.0001,100,0.00001,CURRENT_TIMESTAMP)");
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'SYSTEM','test','bitcoin')",
        SYSTEM);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    String address = cli("-rpcwallet=titan-test", "getnewaddress", "buyer", "bech32");
    sql.update(
        "INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address)"
            + " VALUES(gen_random_uuid(),?,'RBTC','BITCOIN_REGTEST',?)",
        BUYER,
        address);
    var rpc =
        new BitcoinRpc(
            System.getenv("TEST_BITCOIN_DEPOSIT_URL"),
            Path.of(System.getenv("TEST_BITCOIN_DEPOSIT_DIR"), "regtest/.cookie"));
    String miner = cli("-rpcwallet=titan-test", "getnewaddress", "miner", "bech32");
    cli("generatetoaddress", "101", miner);
    String hash = cli("-rpcwallet=titan-test", "sendtoaddress", address, "0.125");
    var engine = new TradingEngine(service, dataSource, 100, false);
    engine.start();
    try {
      var worker = new BitcoinDepositWorker(rpc, scanner, engine, dataSource, SYSTEM);
      worker.runOnce();
      assertThat(state(hash)).isEqualTo("DETECTED");
      assertThat(ledgerCount()).isZero();
      String blocks = cli("generatetoaddress", "2", miner);
      String firstBlock = json.readTree(blocks).get(0).asString();
      worker.runOnce();
      assertThat(state(hash)).isEqualTo("DETECTED");
      assertThat(ledgerCount()).isZero();
      cli("generatetoaddress", "1", miner);
      worker.runOnce();
      assertThat(state(hash)).isEqualTo("CREDITED");
      balance(BUYER, "RBTC", "0.125", "0");
      balance(CLEARING, "RBTC", "-0.125", "0");
      assertThat(ledgerCount()).isEqualTo(1);
      // 조회 위치 저장 전 중단과 재시작을 재현합니다. 같은 입금을 다시 읽어도 원장은 하나입니다.
      engine.stop();
      engine = new TradingEngine(service, dataSource, 100, false);
      engine.start();
      worker = new BitcoinDepositWorker(rpc, scanner, engine, dataSource, SYSTEM);
      sql.execute("UPDATE exchange.bitcoin_scan_position SET block_hash='' WHERE id=1");
      worker.runOnce();
      worker.runOnce();
      assertThat(ledgerCount()).isEqualTo(1);
      // 동일 txid·vout라도 SIM과 regtest가 서로 다른 이벤트임을 확인합니다.
      var sim =
          engine
              .submit(
                  new ObserveDeposit(
                      SYSTEM,
                      "sim-same-hash",
                      "TQUOTE",
                      hash,
                      sql.queryForObject(
                          "SELECT event_index FROM exchange.deposits WHERE transaction_hash=? AND"
                              + " network_code='BITCOIN_REGTEST'",
                          Long.class,
                          hash),
                      "sim-unregistered",
                      "",
                      new java.math.BigDecimal("1"),
                      0,
                      false))
              .await(Duration.ofSeconds(5));
      assertThat(sim.status()).isEqualTo("HELD");
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.deposits WHERE transaction_hash=?",
                  Integer.class,
                  hash))
          .isEqualTo(2);
      cli("invalidateblock", firstBlock);
      worker.runOnce();
      assertThat(state(hash)).isEqualTo("REVIEW_REQUIRED");
      balance(BUYER, "RBTC", "0.125", "0");
      assertThat(ledgerCount()).isEqualTo(1);
    } finally {
      engine.stop();
    }
  }

  private String state(String hash) {
    return sql.queryForObject(
        "SELECT status FROM exchange.deposits WHERE transaction_hash=? AND"
            + " network_code='BITCOIN_REGTEST'",
        String.class,
        hash);
  }

  private int ledgerCount() {
    return sql.queryForObject(
        "SELECT count(*) FROM exchange.ledger_transactions WHERE type='DEPOSIT_CREDIT'",
        Integer.class);
  }

  private String cli(String... args) throws Exception {
    var command = new ArrayList<String>();
    command.add(System.getenv("TEST_BITCOIN_CLI"));
    command.add("-regtest");
    command.add("-datadir=" + System.getenv("TEST_BITCOIN_DEPOSIT_DIR"));
    command.add("-rpcport=" + System.getenv("TEST_BITCOIN_DEPOSIT_PORT"));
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
