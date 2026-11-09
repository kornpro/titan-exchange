package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.partner.*;
import com.titanexchange.ramp.*;
import com.titanexchange.replay.FinancialReplayService;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "titan.partner.enabled=true",
      "titan.ramp.enabled=true",
      "titan.ramp.max-pending-per-partner=2",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"local\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}",
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050"
    })
class RampDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71),
      ADMIN_ACTOR = uuid(72),
      SYSTEM = uuid(90),
      CLEARING = uuid(80);
  @Autowired TradingEngine engine;
  @Autowired PartnerManagementService partners;
  @Autowired RampService ramps;
  @Autowired RampMapper mapper;
  @Autowired FinancialReplayService financial;
  @LocalServerPort int port;
  PartnerManagementService.Created company;

  @BeforeEach
  void setup() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','test','ramp-admin'),(?,'SYSTEM','test','ramp-worker')",
        ADMIN_ACTOR,
        SYSTEM);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'test')",
        ADMIN,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='SUPERADMIN'",
        ADMIN);
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES(?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    company = partners.create(ADMIN, "ramp-company", 1000, "https://localhost/hook", "local", "시험");
    sql.update("UPDATE exchange.balances SET available=100000 WHERE account_id=?", SELLER);
    policy("100", true);
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  void policy(String price, boolean enabled) {
    ramps.configure(
        ADMIN,
        new RampService.Policy(
            company.partnerId(),
            MARKET,
            SELLER,
            price,
            "1",
            "2",
            "10000",
            60,
            120,
            "sim-source",
            "sim-beneficiary",
            true,
            enabled,
            "시험 계약"));
  }

  OrderOutcome submit(TradingRequest t) throws Exception {
    return engine.submit(t).await(Duration.ofSeconds(5));
  }

  UUID quote(String key, String direction, String amount) throws Exception {
    return submit(
            new RampTask.Quote(company.actorId(), key, MARKET, direction, new BigDecimal(amount)))
        .rampId();
  }

  void action(UUID id, RampTask.Action a) throws Exception {
    UUID actor = company.actorId(), admin = null;
    if (a == RampTask.Action.TRADE) actor = SYSTEM;
    if (Set.of(RampTask.Action.RESUME, RampTask.Action.REFUND, RampTask.Action.CHECK).contains(a)) {
      actor = ADMIN_ACTOR;
      admin = ADMIN;
    }
    submit(new RampTask.Decision(actor, "act-" + UUID.randomUUID(), id, admin, a, "시험"));
  }

  UUID claim(UUID id) throws Exception {
    sql.update(
        "UPDATE exchange.ramps SET next_at=clock_timestamp()-interval '1 second' WHERE id=?", id);
    UUID owner = UUID.randomUUID();
    submit(new RampTask.Claim(SYSTEM, "claim-" + owner, id, owner));
    return owner;
  }

  RampReply reply(UUID id, String phase, String status, String paid) {
    var r = mapper.find(id);
    boolean funding = phase.equals("FUNDING"), input = funding || phase.equals("REFUND");
    BigDecimal amount = funding ? r.inputAmount() : input ? r.funded() : r.outputAmount();
    Instant completed = funding ? r.fundedAt() : r.completedAt();
    if (completed == null) completed = Instant.now();
    return new RampReply(
        id.toString(),
        phase,
        input ? r.inputAsset() : r.outputAsset(),
        amount.toPlainString(),
        input ? r.source() : r.beneficiary(),
        status,
        paid,
        "sim-" + id + "-" + phase,
        completed.toString());
  }

  void report(UUID id, UUID owner, RampReply reply, RampReply funding) throws Exception {
    submit(new RampTask.Report(SYSTEM, "report-" + UUID.randomUUID(), id, owner, reply, funding));
  }

  void funded(UUID id, String amount) throws Exception {
    report(id, claim(id), reply(id, "FUNDING", "CONFIRMED", amount), null);
  }

  void payout(UUID id, String status, String amount) throws Exception {
    var r = mapper.find(id);
    report(id, claim(id), reply(id, r.phase(), status, amount), null);
  }

  void ready(UUID id) {
    sql.update(
        "UPDATE exchange.ramps SET next_at=clock_timestamp()-interval '1 second' WHERE id=?", id);
  }

  @Test
  void onRampReservesConvertsPaysAndReplaysWithoutCreatingMoney() throws Exception {
    financial.initialize(ADMIN, "출발 기준");
    UUID id = quote("on", "ON", "1001");
    action(id, RampTask.Action.ACCEPT);
    balance(SELLER, "TBASE", "99990", "10");
    funded(id, "1001");
    balance(company.accountId(), "TQUOTE", "0", "1001");
    engine.stop();
    engine.start();
    action(id, RampTask.Action.TRADE);
    balance(company.accountId(), "TQUOTE", "0", "0");
    balance(company.accountId(), "TBASE", "0", "10");
    balance(FEE, "TQUOTE", "1", "0");
    payout(id, "PARTIAL", "4");
    payout(id, "PARTIAL", "4");
    payout(id, "CONFIRMED", "10");
    var r = mapper.find(id);
    assertThat(r.status()).isEqualTo("COMPLETED");
    balance(company.accountId(), "TBASE", "0", "0");
    report(
        id,
        claim(id),
        reply(id, "PAYOUT", "CONFIRMED", "10"),
        reply(id, "FUNDING", "CONFIRMED", "1001"));
    assertThat(mapper.find(id).checkStatus()).isEqualTo("MATCH");
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    assertThat(mapper.ledgerTotal(id, "RAMP_PAY", CLEARING, "TBASE")).isEqualByComparingTo("10");
  }

  @Test
  void offRampExchangesCryptoToFiatAndDoesNotUndoTradeAfterPartialPayoutRejection()
      throws Exception {
    UUID id = quote("off", "OFF", "10");
    assertThat(mapper.find(id).outputAmount()).isEqualByComparingTo("999");
    action(id, RampTask.Action.ACCEPT);
    funded(id, "10");
    action(id, RampTask.Action.TRADE);
    payout(id, "PARTIAL", "400");
    payout(id, "REJECTED", "400");
    assertThat(mapper.find(id).status()).isEqualTo("PAYOUT_REJECTED");
    balance(company.accountId(), "TQUOTE", "599", "0");
    balance(FEE, "TQUOTE", "1", "0");
    assertThatThrownBy(() -> action(id, RampTask.Action.REFUND))
        .hasRootCauseMessage("RAMP_CANNOT_REFUND");
    report(
        id,
        claim(id),
        reply(id, "PAYOUT", "REJECTED", "400"),
        reply(id, "FUNDING", "CONFIRMED", "10"));
    assertThat(mapper.find(id).checkStatus()).isEqualTo("MATCH");
  }

  @Test
  void partialFundingRefundsOriginalAssetAndReleasesLiquidityWithoutFee() throws Exception {
    UUID id = quote("partial-input", "ON", "1001");
    action(id, RampTask.Action.ACCEPT);
    funded(id, "500");
    assertThat(mapper.find(id).status()).isEqualTo("REFUND");
    balance(SELLER, "TBASE", "100000", "0");
    payout(id, "PARTIAL", "200");
    payout(id, "CONFIRMED", "500");
    assertThat(mapper.find(id).status()).isEqualTo("REFUNDED");
    balance(company.accountId(), "TQUOTE", "0", "0");
    assertThat(mapper.ledgerTotal(id, "RAMP_TRADE", FEE, "TQUOTE")).isZero();
    report(
        id,
        claim(id),
        reply(id, "REFUND", "CONFIRMED", "500"),
        reply(id, "FUNDING", "CONFIRMED", "500"));
    assertThat(mapper.find(id).checkStatus()).isEqualTo("MATCH");
  }

  @Test
  void expiredQuoteAndUnfundedIntentDoNotConsumeLiquidity() throws Exception {
    UUID id = quote("expired", "ON", "101");
    sql.update(
        "UPDATE exchange.ramps SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
    action(id, RampTask.Action.ACCEPT);
    assertThat(mapper.find(id).status()).isEqualTo("EXPIRED");
    UUID next = quote("empty", "ON", "101");
    action(next, RampTask.Action.ACCEPT);
    report(next, claim(next), reply(next, "FUNDING", "EXPIRED", "0"), null);
    assertThat(mapper.find(next).status()).isEqualTo("EXPIRED");
    balance(SELLER, "TBASE", "100000", "0");
  }

  @Test
  void lateFundingAndDisabledContractRefundInsteadOfTrading() throws Exception {
    UUID late = quote("late", "ON", "101");
    action(late, RampTask.Action.ACCEPT);
    sql.update(
        "UPDATE exchange.ramps SET funding_due_at=clock_timestamp()-interval '1 second' WHERE id=?",
        late);
    funded(late, "101");
    assertThat(mapper.find(late).phase()).isEqualTo("REFUND");
    payout(late, "CONFIRMED", "101");
    UUID disabled = quote("disabled", "ON", "101");
    action(disabled, RampTask.Action.ACCEPT);
    funded(disabled, "101");
    policy("100", false);
    action(disabled, RampTask.Action.TRADE);
    assertThat(mapper.find(disabled).phase()).isEqualTo("REFUND");
    payout(disabled, "CONFIRMED", "101");
    policy("100", true);
    UUID feeDisabled = quote("fee-disabled", "ON", "101");
    action(feeDisabled, RampTask.Action.ACCEPT);
    funded(feeDisabled, "101");
    sql.update(
        "UPDATE exchange.accounts SET status='TRADING_BLOCKED' WHERE id=?",
        mapper.find(feeDisabled).feeAccountId());
    action(feeDisabled, RampTask.Action.TRADE);
    assertThat(mapper.find(feeDisabled).phase()).isEqualTo("REFUND");
  }

  @Test
  void uncertainFundingCannotBeCanceledEvenAfterRetryBudgetReset() throws Exception {
    UUID id = quote("unknown", "ON", "101");
    action(id, RampTask.Action.ACCEPT);
    UUID old = claim(id);
    sql.update(
        "UPDATE exchange.ramps SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
    UUID current = claim(id);
    assertThatThrownBy(() -> report(id, old, reply(id, "FUNDING", "CONFIRMED", "101"), null))
        .hasRootCauseMessage("RAMP_STALE_OWNER");
    report(id, current, RampReply.unknown(), null);
    assertThatThrownBy(() -> report(id, current, reply(id, "FUNDING", "CONFIRMED", "101"), null))
        .hasRootCauseMessage("RAMP_STALE_OWNER");
    sql.update("UPDATE exchange.ramps SET attempts=10 WHERE id=?", id);
    claim(id);
    assertThat(mapper.find(id).status()).isEqualTo("REVIEW");
    action(id, RampTask.Action.RESUME);
    assertThatThrownBy(() -> action(id, RampTask.Action.CANCEL))
        .hasRootCauseMessage("RAMP_CANNOT_CANCEL");
    balance(SELLER, "TBASE", "99999", "1");
  }

  @Test
  void concurrentAcceptAndFrozenQuoteUseOneReservation() throws Exception {
    UUID id = quote("frozen", "ON", "101");
    policy("200", true);
    var task =
        new RampTask.Decision(
            company.actorId(), "accept-once", id, null, RampTask.Action.ACCEPT, "수락");
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var calls = new ArrayList<Future<OrderOutcome>>();
      for (int i = 0; i < 12; i++) calls.add(pool.submit(() -> submit(task)));
      Set<UUID> commands = new HashSet<>();
      for (var f : calls) commands.add(f.get(10, TimeUnit.SECONDS).commandId());
      assertThat(commands).hasSize(1);
    }
    assertThat(mapper.find(id).outputAmount()).isEqualByComparingTo("1");
    balance(SELLER, "TBASE", "99999", "1");
    action(id, RampTask.Action.CANCEL);
    balance(SELLER, "TBASE", "100000", "0");
  }

  @Test
  void badResponseAndInsufficientLiquidityNeverSpendMoreMoney() throws Exception {
    UUID id = quote("low", "ON", "1001");
    sql.update(
        "UPDATE exchange.balances SET available=1 WHERE account_id=? AND asset_code='TBASE'",
        SELLER);
    assertThatThrownBy(() -> action(id, RampTask.Action.ACCEPT))
        .hasRootCauseMessage("RAMP_INSUFFICIENT_LIQUIDITY");
    sql.update(
        "UPDATE exchange.balances SET available=100 WHERE account_id=? AND asset_code='TBASE'",
        SELLER);
    action(id, RampTask.Action.ACCEPT);
    var good = reply(id, "FUNDING", "CONFIRMED", "1001");
    report(
        id,
        claim(id),
        new RampReply(
            good.rampId(),
            good.phase(),
            "WRONG",
            good.amount(),
            good.beneficiary(),
            good.status(),
            good.settled(),
            good.providerId(),
            good.completedAt()),
        null);
    assertThat(mapper.find(id).status()).isEqualTo("REVIEW");
    assertThat(mapper.find(id).funded()).isZero();
    balance(SELLER, "TBASE", "90", "10");
  }

  @Test
  void pendingLimitCursorAndCrossCompanyIsolation() throws Exception {
    UUID first = quote("page-1", "ON", "101"), second = quote("page-2", "OFF", "1");
    assertThatThrownBy(() -> quote("full", "ON", "101")).hasRootCauseMessage("RAMP_BACKLOG_FULL");
    var page =
        ramps.list(
            company.partnerId(),
            Instant.now().minusSeconds(60),
            Instant.now().plusSeconds(60),
            null,
            1);
    assertThat(page.get("hasNext")).isEqualTo(true);
    assertThat(page.get("nextCursor")).isNotNull();
    assertThat(
            ramps
                .list(
                    company.partnerId(),
                    Instant.now().minusSeconds(60),
                    Instant.now().plusSeconds(60),
                    UUID.fromString(page.get("nextCursor").toString()),
                    1)
                .get("hasNext"))
        .isEqualTo(false);
    var other = partners.create(ADMIN, "ramp-other", 1000, "https://localhost/hook", "local", "시험");
    assertThatThrownBy(() -> ramps.detail(first, other.partnerId()))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    assertThatThrownBy(
            () ->
                submit(
                    new RampTask.Decision(
                        other.actorId(), "foreign", first, null, RampTask.Action.ACCEPT, "오류")))
        .hasRootCauseMessage("RAMP_NOT_FOUND");
    action(second, RampTask.Action.CANCEL);
    quote("space", "ON", "101");
  }

  @Test
  void realHttpsLostPayoutReplySurvivesProviderAndEngineRestart(@TempDir Path directory)
      throws Exception {
    UUID id = quote("https", "ON", "101");
    action(id, RampTask.Action.ACCEPT);
    try (var bank = new RampMockProvider(directory)) {
      bank.mode("{\"PAYOUT\":\"DROP_RESPONSE_AFTER_COMMIT\"}");
      var worker = new RampWorker(engine, mapper, bank.gateway, SYSTEM, 1);
      assertThat(worker.runOnce()).isTrue();
      assertThat(mapper.find(id).status()).isEqualTo("READY_TRADE");
      assertThat(worker.runOnce()).isTrue();
      assertThat(mapper.find(id).status()).isEqualTo("PAYOUT");
      worker.runOnce();
      assertThat(mapper.find(id).paid()).isZero();
      engine.stop();
      bank.restart();
      engine.start();
      ready(id);
      worker = new RampWorker(engine, mapper, bank.gateway, SYSTEM, 1);
      worker.runOnce();
      assertThat(mapper.find(id).status()).isEqualTo("COMPLETED");
      ready(id);
      worker.runOnce();
      assertThat(mapper.find(id).checkStatus()).isEqualTo("MATCH");
      assertThat(mapper.ledgerTotal(id, "RAMP_PAY", CLEARING, "TBASE")).isEqualByComparingTo("1");
      bank.mode("{\"PAYOUT\":\"TAMPER_SIGNATURE\"}");
      assertThat(bank.gateway.lookup(mapper.find(id), "PAYOUT").status()).isEqualTo("UNKNOWN");
      bank.mode("{\"FUNDING\":\"WRONG_ASSET\"}");
      action(id, RampTask.Action.CHECK);
      worker.runOnce();
      assertThat(mapper.find(id).checkStatus()).isEqualTo("MISMATCH");
    }
  }

  @Test
  void httpRequiresSeparateRampScopeAndFindsOriginalRequestResult() throws Exception {
    var old = partners.issue(ADMIN, company.partnerId(), true, true, true, 30, "기존 키");
    var ramp = partners.issue(ADMIN, company.partnerId(), true, false, false, true, 30, "Ramp 키");
    String body =
        "{\"requestId\":\"http-quote\",\"marketId\":\""
            + MARKET
            + "\",\"direction\":\"ON\",\"amount\":\"101\"}";
    try (var client = HttpClient.newHttpClient()) {
      assertThat(http(client, old.token(), "/partner/v1/ramps/quotes", body).statusCode())
          .isEqualTo(403);
      var response = http(client, ramp.token(), "/partner/v1/ramps/quotes", body);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).contains("rampId");
      assertThat(http(client, ramp.token(), "/partner/v1/results/http-quote", null).body())
          .contains("RAMP_QUOTED");
    }
  }

  HttpResponse<String> http(HttpClient c, String token, String path, String body) throws Exception {
    var b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Authorization", "Bearer " + token);
    if (body != null)
      b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
    return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void reportFailureRollsBackLedgerAndRecoveryCanApplyExactlyOnce() throws Exception {
    UUID id = quote("rollback", "ON", "101");
    action(id, RampTask.Action.ACCEPT);
    UUID owner = claim(id);
    var proof = reply(id, "FUNDING", "CONFIRMED", "101");
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_ramp() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test ramp failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_ramp BEFORE INSERT ON exchange.ramp_checks FOR EACH ROW EXECUTE"
            + " FUNCTION exchange.test_fail_ramp()");
    try {
      assertThatThrownBy(() -> report(id, owner, proof, null)).isInstanceOf(Exception.class);
      assertThat(mapper.find(id).funded()).isZero();
      assertThat(mapper.ledgerTotal(id, "RAMP_FUND", company.accountId(), "TQUOTE")).isZero();
    } finally {
      sql.execute("DROP TRIGGER test_fail_ramp ON exchange.ramp_checks");
      sql.execute("DROP FUNCTION exchange.test_fail_ramp()");
    }
    engine.stop();
    engine.start();
    report(id, owner, proof, null);
    assertThat(mapper.ledgerTotal(id, "RAMP_FUND", company.accountId(), "TQUOTE"))
        .isEqualByComparingTo("101");
    assertThat(mapper.find(id).status()).isEqualTo("READY_TRADE");
  }

  @Test
  void administratorRefundBeforeTradeAndRejectedRefundKeepUnreturnedFundsReserved()
      throws Exception {
    UUID id = quote("admin-refund", "ON", "101");
    action(id, RampTask.Action.ACCEPT);
    funded(id, "101");
    action(id, RampTask.Action.REFUND);
    payout(id, "PARTIAL", "40");
    payout(id, "REJECTED", "40");
    assertThat(mapper.find(id).status()).isEqualTo("REVIEW");
    balance(company.accountId(), "TQUOTE", "0", "61");
    assertThat(mapper.find(id).traded()).isFalse();
    balance(SELLER, "TBASE", "100000", "0");
    action(id, RampTask.Action.RESUME);
    assertThat(mapper.find(id).phase()).isEqualTo("REFUND");
    assertThatThrownBy(() -> action(id, RampTask.Action.CANCEL))
        .hasRootCauseMessage("RAMP_CANNOT_CANCEL");
  }
}
