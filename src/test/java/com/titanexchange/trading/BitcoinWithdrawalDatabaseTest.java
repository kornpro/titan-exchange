package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.bitcoin.*;
import com.titanexchange.withdrawal.*;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@EnabledIfEnvironmentVariable(named = "TEST_BITCOIN_DEPOSIT_DIR", matches = ".+")
@TestPropertySource(
    properties = {
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050",
      "titan.bitcoin.expense-account-id=00000000-0000-0000-0000-00000000005d"
    })
class BitcoinWithdrawalDatabaseTest extends TradingDatabaseSupport {
  @Autowired BitcoinWithdrawalMapper signed;
  @Autowired WithdrawalTransferMapper transfers;
  @Autowired com.titanexchange.reconciliation.TransferCheckService checks;
  @Autowired com.titanexchange.admin.AdminWithdrawalHistoryMapper history;
  private static final UUID EXPENSE = uuid(93);
  private static final UUID SYSTEM = uuid(90),
      CLEARING = uuid(80),
      ADMIN_ACTOR = uuid(91),
      ADMIN = uuid(92);

  @Test
  void durableSignatureSurvivesRestartAndBroadcastResponseLoss() throws Exception {
    sql.execute("INSERT INTO exchange.assets VALUES ('RBTC',8,TRUE)");
    sql.execute("UPDATE exchange.transfer_networks SET enabled=TRUE WHERE code='BITCOIN_REGTEST'");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('RBTC','BITCOIN_REGTEST',1,3,3,0.0001,100,0.00001,CURRENT_TIMESTAMP)");
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'SYSTEM','test','bitcoin'),(?,'ADMIN','test','bitcoin-admin')",
        SYSTEM,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'test')",
        ADMIN,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available) VALUES"
            + " (?,'CUSTOMER','RBTC',1)",
        BUYER);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'NETWORK_FEE_EXPENSE','ACTIVE')",
        EXPENSE);
    String miner = cli("-rpcwallet=titan-test", "getnewaddress", "withdrawal-miner", "bech32");
    cli("generatetoaddress", "101", miner);
    cli("createwallet", "recipient");
    String address = cli("-rpcwallet=recipient", "getnewaddress", "recipient", "bech32");
    var rpc =
        new BitcoinRpc(
            System.getenv("TEST_BITCOIN_DEPOSIT_URL"),
            Path.of(System.getenv("TEST_BITCOIN_DEPOSIT_DIR"), "regtest/.cookie"));
    assertThatThrownBy(() -> rpc.signPayment("bcrt1invalid", new BigDecimal("0.125")))
        .isInstanceOf(BitcoinRpc.InvalidAddress.class);
    var wallet = new BitcoinWallet(rpc, signed, transfers, transactionManager);
    TradingEngine engine = new TradingEngine(service, dataSource, 100, false);
    engine.start();
    try {
      var request =
          new RequestWithdrawal(
              BUYER_ACTOR, "bitcoin-request", "RBTC", address, "", new BigDecimal("0.125"));
      var outcome = engine.submit(request).await(Duration.ofSeconds(5));
      assertThat(outcome.code()).isEqualTo("WITHDRAWAL_REQUESTED");
      assertThat(engine.submit(request).await(Duration.ofSeconds(5))).isEqualTo(outcome);
      UUID id = outcome.withdrawalId();
      var approval =
          new AdminWithdrawalDecision(
              ADMIN_ACTOR,
              "bitcoin-approve",
              id,
              ADMIN,
              AdminWithdrawalDecision.Action.APPROVE,
              "regtest 확인",
              "127.0.0.1");
      assertThat(engine.submit(approval).await(Duration.ofSeconds(5)).status())
          .isEqualTo("APPROVED");
      UUID attempt = UUID.randomUUID();
      engine
          .submit(new ClaimWithdrawal(SYSTEM, "claim-first", id, attempt))
          .await(Duration.ofSeconds(5));
      var row = transfers.find(id);
      // 서명본을 커밋하고 전파 전에 종료하는 경우를 재현합니다.
      sql.execute(
          "CREATE FUNCTION exchange.reject_signature() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
              + " RAISE EXCEPTION 'test rollback'; END $$");
      sql.execute(
          "CREATE TRIGGER reject_signature BEFORE INSERT ON exchange.bitcoin_signed_withdrawals FOR"
              + " EACH ROW EXECUTE FUNCTION exchange.reject_signature()");
      var firstWallet = wallet;
      assertThatThrownBy(() -> firstWallet.send(row)).isInstanceOf(RuntimeException.class);
      assertThat(signed.find(id)).isNull();
      assertThat(new BigDecimal(cli("-rpcwallet=recipient", "getreceivedbyaddress", address, "0")))
          .isZero();
      sql.execute("DROP TRIGGER reject_signature ON exchange.bitcoin_signed_withdrawals");
      sql.execute("DROP FUNCTION exchange.reject_signature()");
      var saved = wallet.prepare(row);
      assertThat(saved).isNotNull();
      assertThat(rpc.withdrawalConfirmations(saved.transactionId())).isNull();
      assertThat(new BigDecimal(cli("-rpcwallet=recipient", "getreceivedbyaddress", address, "0")))
          .isZero();
      balance(BUYER, "RBTC", "0.87499", "0.12501");
      engine.stop();
      engine = new TradingEngine(service, dataSource, 100, false);
      engine.start();
      wallet = new BitcoinWallet(rpc, signed, transfers, transactionManager);
      assertThat(wallet.prepare(row).transactionId()).isEqualTo(saved.transactionId());
      // 전파 성공 뒤 응답/보고를 잃어도 동일 서명본만 다시 사용합니다.
      assertThat(wallet.lookup(row).outcome()).isEqualTo(WalletGateway.Outcome.ACCEPTED);
      assertThat(wallet.lookup(row).transactionId()).isEqualTo(saved.transactionId());
      assertThat(signed.find(id).rawTransaction()).isEqualTo(saved.rawTransaction());
      assertThat(new BigDecimal(cli("-rpcwallet=recipient", "getreceivedbyaddress", address, "0")))
          .isEqualByComparingTo("0.125");
      engine
          .submit(new ReportWithdrawal(SYSTEM, "report-first", id, attempt, wallet.lookup(row)))
          .await(Duration.ofSeconds(5));
      assertThat(transfers.find(id).status()).isEqualTo("BROADCAST");
      cli("generatetoaddress", "2", miner);
      assertThat(wallet.lookup(transfers.find(id)).outcome())
          .isEqualTo(WalletGateway.Outcome.ACCEPTED);
      cli("generatetoaddress", "1", miner);
      assertThat(wallet.lookup(transfers.find(id)).outcome())
          .isEqualTo(WalletGateway.Outcome.CONFIRMED);
      sql.update("UPDATE exchange.withdrawals SET next_check_at=clock_timestamp() WHERE id=?", id);
      var worker = new WithdrawalWorker(engine, transfers, wallet, SYSTEM);
      worker.enableNetworks(false, true);
      // 비용 연결 저장 단계에서 실패하면 앞서 쓴 출금 정산과 비용 원장도 모두 롤백합니다.
      sql.execute(
          "CREATE FUNCTION exchange.reject_mining_fee() RETURNS trigger LANGUAGE plpgsql AS $$"
              + " BEGIN RAISE EXCEPTION 'test fee rollback'; END $$");
      sql.execute(
          "CREATE TRIGGER reject_mining_fee BEFORE UPDATE OF fee_command_id ON"
              + " exchange.bitcoin_signed_withdrawals FOR EACH ROW EXECUTE FUNCTION"
              + " exchange.reject_mining_fee()");
      assertThat(worker.runOnce()).isTrue();
      assertThat(transfers.find(id).status()).isEqualTo("BROADCAST");
      assertThat(signed.miningFee(id).commandId()).isNull();
      balance(BUYER, "RBTC", "0.87499", "0.12501");
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.ledger_transactions WHERE type IN"
                      + " ('WITHDRAWAL_SETTLE','BITCOIN_MINING_FEE')",
                  Integer.class))
          .isZero();
      sql.execute("DROP TRIGGER reject_mining_fee ON exchange.bitcoin_signed_withdrawals");
      sql.execute("DROP FUNCTION exchange.reject_mining_fee()");
      engine.stop();
      engine = new TradingEngine(service, dataSource, 100, false);
      engine.start();
      sql.update(
          "UPDATE exchange.withdrawals SET lease_until=clock_timestamp()-interval '1"
              + " second',next_check_at=clock_timestamp() WHERE id=?",
          id);
      worker = new WithdrawalWorker(engine, transfers, wallet, SYSTEM);
      worker.enableNetworks(false, true);
      assertThat(worker.runOnce()).isTrue();
      assertThat(transfers.find(id).status()).isEqualTo("CONFIRMED");
      balance(BUYER, "RBTC", "0.87499", "0");
      balance(
          CLEARING, "RBTC", new BigDecimal("0.125").add(saved.miningFee()).toPlainString(), "0");
      balance(EXPENSE, "RBTC", saved.miningFee().negate().toPlainString(), "0");
      assertThat(saved.miningFee()).isPositive();
      assertThat(signed.miningFee(id).commandId()).isNotNull();
      assertThat(history.miningFee(id).amount()).isEqualByComparingTo(saved.miningFee());
      assertThat(history.miningFee(id).commandId())
          .isEqualTo(signed.miningFee(id).commandId().toString());
      assertThat(checks.check("WITHDRAWAL", id).passed()).isTrue();
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.ledger_transactions WHERE"
                      + " type='BITCOIN_MINING_FEE'",
                  Integer.class))
          .isEqualTo(1);
      balance(FEE, "RBTC", "0.00001", "0");
      assertThat(worker.runOnce()).isFalse();
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.ledger_transactions WHERE"
                      + " type='WITHDRAWAL_SETTLE'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.bitcoin_signed_withdrawals", Integer.class))
          .isEqualTo(1);
      // 이전 버전의 비용 미연결과 원장 항목 누락은 정상으로 통과시키지 않습니다.
      var feeCommand = signed.miningFee(id).commandId();
      sql.update(
          "UPDATE exchange.bitcoin_signed_withdrawals SET"
              + " fee_command_id=NULL,expense_account_id=NULL WHERE withdrawal_id=?",
          id);
      assertThat(checks.check("WITHDRAWAL", id).passed()).isFalse();
      sql.update(
          "UPDATE exchange.bitcoin_signed_withdrawals SET fee_command_id=?,expense_account_id=?"
              + " WHERE withdrawal_id=?",
          feeCommand,
          EXPENSE,
          id);
      assertThat(checks.check("WITHDRAWAL", id).passed()).isTrue();
      sql.update("DELETE FROM exchange.ledger_entries WHERE account_id=?", EXPENSE);
      assertThat(checks.check("WITHDRAWAL", id).passed()).isFalse();
    } finally {
      sql.execute(
          "DROP TRIGGER IF EXISTS reject_mining_fee ON exchange.bitcoin_signed_withdrawals");
      sql.execute("DROP FUNCTION IF EXISTS exchange.reject_mining_fee()");
      engine.stop();
    }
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
