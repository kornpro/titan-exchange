package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.partner.*;
import com.titanexchange.replay.FinancialReplayService;
import com.titanexchange.settlement.*;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "titan.partner.enabled=true",
      "titan.settlement.enabled=true",
      "titan.settlement.max-pending-per-partner=2",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"local\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}",
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050"
    })
class SettlementDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71),
      ADMIN_ACTOR = uuid(72),
      SYSTEM = uuid(90),
      CLEARING = uuid(80);
  @Autowired TradingEngine engine;
  @Autowired PartnerManagementService partners;
  @Autowired SettlementService settlements;
  @Autowired SettlementMapper mapper;
  @Autowired FinancialReplayService financial;
  @LocalServerPort int port;
  PartnerManagementService.Created company;

  @BeforeEach
  void setup() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','test','settlement-admin'),(?,'SYSTEM','test','settlement-worker')",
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
    company =
        partners.create(ADMIN, "settlement-company", 1000, "https://localhost/hook", "local", "시험");
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available)"
            + " VALUES(?,'CUSTOMER','TQUOTE',1000)",
        company.accountId());
    policy("1", "23:59:59");
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  void policy(String fee, String cutoff) {
    settlements.configure(
        ADMIN,
        new SettlementService.Policy(
            company.partnerId(),
            "TQUOTE",
            "sim-company",
            fee,
            "1",
            "1000",
            "UTC",
            cutoff,
            true,
            "시험 계약"));
  }

  OrderOutcome submit(TradingRequest task) throws Exception {
    return engine.submit(task).await(Duration.ofSeconds(10));
  }

  UUID create(String key, String amount) throws Exception {
    return submit(
            new SettlementTask.Create(company.actorId(), key, "TQUOTE", new BigDecimal(amount)))
        .settlementId();
  }

  void action(UUID id, SettlementTask.Action action) throws Exception {
    submit(
        new SettlementTask.Decision(
            ADMIN_ACTOR, UUID.randomUUID().toString(), id, ADMIN, action, "시험 조치"));
  }

  UUID claim(UUID id) throws Exception {
    sql.update(
        "UPDATE exchange.partner_settlements SET next_at=clock_timestamp()-interval '1 second'"
            + " WHERE id=?",
        id);
    UUID owner = UUID.randomUUID();
    submit(new SettlementTask.Claim(SYSTEM, "claim-" + owner, id, owner));
    return owner;
  }

  void report(UUID id, UUID owner, String state, String paid, String fee) throws Exception {
    var row = mapper.find(id);
    submit(
        new SettlementTask.Report(
            SYSTEM,
            "report-" + owner,
            id,
            owner,
            new SettlementReply(
                id.toString(),
                row.asset(),
                row.beneficiary(),
                row.amount().toPlainString(),
                row.fee().toPlainString(),
                state,
                paid,
                fee,
                "provider-" + id,
                Set.of("CONFIRMED", "REJECTED").contains(state)
                    ? (row.completedAt() == null ? Instant.now() : row.completedAt()).toString()
                    : null)));
  }

  BigDecimal balance(String column) {
    return sql.queryForObject(
        "SELECT " + column + " FROM exchange.balances WHERE account_id=? AND asset_code='TQUOTE'",
        BigDecimal.class,
        company.accountId());
  }

  @Test
  void partialPaymentDuplicateAndFinalFeePreserveLedgerAndRestart() throws Exception {
    financial.initialize(ADMIN, "정산 전 기준");
    UUID id = create("request-one", "100");
    assertThat(create("request-one", "100")).isEqualTo(id);
    assertThatThrownBy(() -> create("request-one", "101"))
        .hasRootCauseMessage("IDEMPOTENCY_KEY_CONFLICT");
    assertThat(balance("available")).isEqualByComparingTo("899");
    assertThat(balance("reserved")).isEqualByComparingTo("101");
    action(id, SettlementTask.Action.APPROVE);
    report(id, claim(id), "PARTIAL", "40", "0");
    report(id, claim(id), "PARTIAL", "40", "0");
    assertThat(mapper.paidLedger(id, CLEARING)).isEqualByComparingTo("40");
    assertThat(balance("reserved")).isEqualByComparingTo("61");
    engine.stop();
    engine.start();
    report(id, claim(id), "CONFIRMED", "100", "1");
    assertThat(balance("reserved")).isZero();
    assertThat(mapper.paidLedger(id, CLEARING)).isEqualByComparingTo("100");
    assertThat(mapper.paidLedger(id, FEE)).isEqualByComparingTo("1");
    report(id, claim(id), "CONFIRMED", "100", "1");
    assertThat(mapper.find(id).checkStatus()).isEqualTo("MATCH");
    assertThat(financial.compare().status()).isEqualTo("MATCH");
  }

  @Test
  void partialRejectionReturnsOnlyUnpaidPrincipalAndFee() throws Exception {
    UUID id = create("partial-reject", "100");
    action(id, SettlementTask.Action.APPROVE);
    report(id, claim(id), "PARTIAL", "40", "0");
    report(id, claim(id), "REJECTED", "40", "0");
    assertThat(balance("available")).isEqualByComparingTo("960");
    assertThat(balance("reserved")).isZero();
    assertThat(mapper.find(id).status()).isEqualTo("REJECTED");
    assertThat(mapper.paidLedger(id, FEE)).isZero();
  }

  @Test
  void staleOwnerUnknownExhaustionAndResumeNeverAllowUnsafeCancellation() throws Exception {
    UUID id = create("unknown", "100");
    action(id, SettlementTask.Action.APPROVE);
    UUID old = claim(id);
    sql.update(
        "UPDATE exchange.partner_settlements SET lease_until=clock_timestamp()-interval '1 second'"
            + " WHERE id=?",
        id);
    UUID current = claim(id);
    assertThatThrownBy(() -> report(id, old, "CONFIRMED", "100", "1"))
        .hasRootCauseMessage("SETTLEMENT_STALE_OWNER");
    submit(
        new SettlementTask.Report(
            SYSTEM, "unknown-report", id, current, SettlementReply.unknown()));
    // 담당권을 반환한 뒤 같은 작업자가 새 명령으로 다시 보고해도 업무 오류로 거절합니다.
    assertThatThrownBy(() -> report(id, current, "CONFIRMED", "100", "1"))
        .hasRootCauseMessage("SETTLEMENT_STALE_OWNER");
    sql.update(
        "UPDATE exchange.partner_settlements SET attempts=10,next_at=clock_timestamp()-interval '1"
            + " second' WHERE id=?",
        id);
    claim(id);
    assertThat(mapper.find(id).status()).isEqualTo("REVIEW");
    action(id, SettlementTask.Action.RESUME);
    assertThatThrownBy(() -> action(id, SettlementTask.Action.CANCEL))
        .hasRootCauseMessage("SETTLEMENT_CANNOT_CANCEL");
    assertThat(balance("reserved")).isEqualByComparingTo("101");
    assertThat(
            sql.queryForObject(
                "SELECT outcome FROM exchange.settlement_attempts WHERE id=?", String.class, old))
        .isEqualTo("UNKNOWN");
  }

  @Test
  void mismatchedCurrencyAndDecreasingPaidHoldFundsForReview() throws Exception {
    UUID id = create("mismatch", "100");
    action(id, SettlementTask.Action.APPROVE);
    report(id, claim(id), "PARTIAL", "40", "0");
    report(id, claim(id), "PARTIAL", "30", "0");
    assertThat(mapper.find(id).status()).isEqualTo("REVIEW");
    assertThat(mapper.find(id).checkStatus()).isEqualTo("MISMATCH");
    assertThat(balance("reserved")).isEqualByComparingTo("61");
  }

  @Test
  void cancellationAndCutoffKeepContractSnapshot() throws Exception {
    UUID id = create("cancel", "100");
    policy("5", "00:00:00");
    assertThat(mapper.find(id).fee()).isEqualByComparingTo("1");
    assertThatThrownBy(() -> create("closed", "100"))
        .hasRootCauseMessage("SETTLEMENT_CUTOFF_CLOSED");
    submit(
        new SettlementTask.Decision(
            company.actorId(), "cancel-one", id, null, SettlementTask.Action.CANCEL, "취소"));
    assertThat(balance("available")).isEqualByComparingTo("1000");
    assertThat(balance("reserved")).isZero();
  }

  @Test
  void parallelSameRequestReservesOnce() throws Exception {
    try (var pool = Executors.newFixedThreadPool(6)) {
      List<Future<UUID>> futures = new ArrayList<>();
      for (int i = 0; i < 12; i++) futures.add(pool.submit(() -> create("same", "100")));
      Set<UUID> ids = new HashSet<>();
      for (var future : futures) ids.add(future.get(10, TimeUnit.SECONDS));
      assertThat(ids).hasSize(1);
      assertThat(balance("reserved")).isEqualByComparingTo("101");
    }
  }

  @Test
  void apiNeedsSeparateSettlementPermissionAndHidesOtherCompany() throws Exception {
    var ordinary = partners.issue(ADMIN, company.partnerId(), true, true, 1, "기존 키");
    var permitted = partners.issue(ADMIN, company.partnerId(), true, false, true, 1, "정산 키");
    try (var client = HttpClient.newHttpClient()) {
      String body = "{\"requestId\":\"api\",\"asset\":\"TQUOTE\",\"amount\":\"100\"}";
      assertThat(
              http(client, ordinary.token(), "POST", "/partner/v1/settlements", body).statusCode())
          .isEqualTo(403);
      var created = http(client, permitted.token(), "POST", "/partner/v1/settlements", body);
      assertThat(created.statusCode()).isEqualTo(200);
      var tree = tools.jackson.databind.json.JsonMapper.builder().build().readTree(created.body());
      String id = tree.get("settlementId").asString();
      assertThat(http(client, permitted.token(), "GET", "/partner/v1/results/api", null).body())
          .contains(id);
      assertThat(
              http(
                      client,
                      permitted.token(),
                      "GET",
                      "/partner/v1/settlements?from="
                          + LocalDate.now(ZoneOffset.UTC)
                          + "&to="
                          + LocalDate.now(ZoneOffset.UTC).plusDays(1),
                      null)
                  .body())
          .contains(id);
      var other =
          partners.create(ADMIN, "other-company", 60, "https://localhost/hook", "local", "시험");
      var otherKey = partners.issue(ADMIN, other.partnerId(), true, false, true, 1, "다른 회사");
      assertThat(
              http(client, otherKey.token(), "GET", "/partner/v1/settlements/" + id, null)
                  .statusCode())
          .isEqualTo(404);
      assertThat(
              http(
                      client,
                      otherKey.token(),
                      "POST",
                      "/partner/v1/settlements/" + id + "/cancel",
                      "{\"requestId\":\"bad\",\"reason\":\"다른 회사\"}")
                  .statusCode())
          .isEqualTo(404);
    }
  }

  @Test
  void realHttpsLostReplyAndProviderRestartPayExactlyOneObligation(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
    UUID id = create("https", "100");
    action(id, SettlementTask.Action.APPROVE);
    try (var provider = new SettlementMockProvider(folder)) {
      provider.mode("DROP_RESPONSE_AFTER_COMMIT");
      var worker = new SettlementWorker(engine, mapper, provider.gateway, SYSTEM, 1);
      assertThat(worker.runOnce()).isTrue();
      assertThat(mapper.find(id).status()).isEqualTo("UNKNOWN");
      assertThat(balance("reserved")).isEqualByComparingTo("101");
      provider.restart();
      worker = new SettlementWorker(engine, mapper, provider.gateway, SYSTEM, 1);
      sql.update(
          "UPDATE exchange.partner_settlements SET next_at=clock_timestamp()-interval '1 second'"
              + " WHERE id=?",
          id);
      assertThat(worker.runOnce()).isTrue();
      assertThat(mapper.find(id).status()).isEqualTo("CONFIRMED");
      assertThat(mapper.paidLedger(id, CLEARING)).isEqualByComparingTo("100");
      assertThat(provider.gateway.submit(mapper.find(id)).status())
          .isEqualTo("UNKNOWN"); // 전송 응답만 다시 유실, 중복 지급 없음
      provider.mode("CONFIRMED");
      assertThat(provider.gateway.lookup(mapper.find(id)).paid()).startsWith("100");
      provider.mode("TAMPER_SIGNATURE");
      assertThat(provider.gateway.lookup(mapper.find(id)).status()).isEqualTo("UNKNOWN");
      provider.mode("WRONG_ASSET");
      sql.update(
          "UPDATE exchange.partner_settlements SET next_at=clock_timestamp()-interval '1 second'"
              + " WHERE id=?",
          id);
      worker.runOnce();
      assertThat(mapper.find(id).checkStatus()).isEqualTo("MISMATCH");
      assertThat(mapper.paidLedger(id, CLEARING)).isEqualByComparingTo("100");
    }
  }

  @Test
  void checkFailureRollsBackPaymentAndEngineCanRecover() throws Exception {
    UUID id = create("rollback", "100");
    action(id, SettlementTask.Action.APPROVE);
    UUID owner = claim(id);
    sql.execute(
        "CREATE FUNCTION exchange.test_settlement_failure() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN RAISE EXCEPTION 'test check failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_settlement_failure BEFORE INSERT ON exchange.settlement_checks FOR"
            + " EACH ROW EXECUTE FUNCTION exchange.test_settlement_failure()");
    try {
      assertThatThrownBy(() -> report(id, owner, "CONFIRMED", "100", "1"))
          .isInstanceOf(ExecutionException.class);
    } finally {
      sql.execute("DROP TRIGGER test_settlement_failure ON exchange.settlement_checks");
      sql.execute("DROP FUNCTION exchange.test_settlement_failure()");
    }
    engine.stop();
    engine.start();
    assertThat(balance("reserved")).isEqualByComparingTo("101");
    assertThat(mapper.find(id).paid()).isZero();
    report(id, owner, "CONFIRMED", "100", "1");
    assertThat(mapper.paidLedger(id, CLEARING)).isEqualByComparingTo("100");
  }

  @Test
  void lateConfirmationIsNotReportedAsT0AndTwoWorkersCannotOwnTheSameTransfer() throws Exception {
    UUID id = create("late", "100");
    action(id, SettlementTask.Action.APPROVE);
    UUID owner = claim(id);
    assertThatThrownBy(() -> claim(id)).hasRootCauseMessage("SETTLEMENT_BUSY");
    sql.update(
        "UPDATE exchange.partner_settlements SET"
            + " business_date=business_date-1,due_at=clock_timestamp()-interval '1 second' WHERE"
            + " id=?",
        id);
    report(id, owner, "CONFIRMED", "100", "1");
    String body =
        mapper
            .list(
                company.partnerId(),
                LocalDate.now(ZoneOffset.UTC).minusDays(1),
                LocalDate.now(ZoneOffset.UTC).plusDays(1),
                null,
                50)
            .getFirst();
    assertThat(body).contains("MISSED");
    assertThat(balance("reserved")).isZero();
  }

  @Test
  void pendingLimitAndDateCursorKeepNewWorkBounded() throws Exception {
    UUID first = create("limit-1", "100");
    UUID second = create("limit-2", "100");
    assertThatThrownBy(() -> create("limit-3", "100"))
        .hasRootCauseMessage("SETTLEMENT_BACKLOG_FULL");
    var day = LocalDate.now(ZoneOffset.UTC);
    var page = settlements.list(company.partnerId(), day, day.plusDays(1), null, 1);
    assertThat(page.get("hasNext")).isEqualTo(true);
    var next =
        settlements.list(
            company.partnerId(),
            day,
            day.plusDays(1),
            UUID.fromString((String) page.get("nextCursor")),
            1);
    assertThat(next.get("hasNext")).isEqualTo(false);
    action(first, SettlementTask.Action.CANCEL);
    assertThat(create("limit-3", "100")).isNotEqualTo(second);
  }

  HttpResponse<String> http(HttpClient c, String token, String method, String path, String body)
      throws Exception {
    return c.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
