package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.compliance.*;
import com.titanexchange.matching.Side;
import com.titanexchange.partner.PartnerManagementService;
import com.titanexchange.ramp.RampService;
import com.titanexchange.settlement.SettlementService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
    properties = {
      "titan.compliance.enabled=true",
      "titan.partner.enabled=true",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"local\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\"}",
      "titan.transfers.clearing-account-id=00000000-0000-0000-0000-000000000050"
    })
class ComplianceDatabaseTest extends TradingDatabaseSupport {
  static final UUID MAKER = uuid(71), CHECKER = uuid(73), CLEARING = uuid(80);
  @Autowired TradingEngine engine;
  @Autowired ComplianceCases cases;
  @Autowired ComplianceGate gate;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
  @Autowired ComplianceMapper mapper;
  @Autowired ComplianceReviewService reviews;
  @Autowired PartnerManagementService partners;
  @Autowired RampService ramps;
  @Autowired SettlementService settlements;

  @BeforeEach
  void setup() {
    for (int n : new int[] {71, 73}) {
      sql.update(
          "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES(?,'ADMIN','test',?)",
          uuid(n + 1),
          "compliance-" + n);
      sql.update(
          "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'test')",
          uuid(n),
          uuid(n + 1));
      sql.update(
          "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
              + " code='SUPERADMIN'",
          uuid(n));
    }
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES(?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  OrderOutcome run(TradingRequest task) throws Exception {
    return engine.submit(task).await(Duration.ofSeconds(10));
  }

  PlaceOrder order(UUID actor, String key) {
    return new PlaceOrder(actor, key, MARKET, Side.BUY, new BigDecimal("10"), BigDecimal.ONE);
  }

  void held(TradingRequest task, String code) {
    assertThatThrownBy(() -> run(task))
        .isInstanceOf(ExecutionException.class)
        .hasRootCauseMessage(code);
  }

  UUID latest(UUID actor, String kind) {
    return sql.queryForObject(
        "SELECT id FROM exchange.compliance_cases WHERE actor_id=? AND kind=? ORDER BY created_at"
            + " DESC LIMIT 1",
        UUID.class,
        actor,
        kind);
  }

  ComplianceReviewService.Evidence proof(UUID id, String sanctions, String travel) {
    var c = mapper.readCase(id);
    boolean identity = c.kind().equals("IDENTITY");
    boolean business = mapper.business(UUID.fromString(c.actorId()));
    return new ComplianceReviewService.Evidence(
        business ? "BUSINESS" : "PERSON",
        "sim-identity",
        business ? "sim-owner" : null,
        sanctions,
        identity ? null : "sim-counterparty",
        identity ? "NOT_APPLICABLE" : travel,
        identity ? null : "sim-transfer",
        c.fingerprint());
  }

  void ready(UUID id) {
    reviews.evidence(
        MAKER, id, mapper.readCase(id).revision(), proof(id, "CLEAR", "MATCH"), "모의 자료 확인");
  }

  void approve(UUID id) {
    ready(id);
    reviews.decide(CHECKER, id, mapper.readCase(id).revision(), true, 30, "모의 승인");
  }

  void identity(UUID actor) {
    UUID id =
        cases.prepare(
            actor, "IDENTITY", "identity", ComplianceGate.digest(actor.toString()), null, null);
    approve(id);
  }

  RequestWithdrawal withdrawal(String key, String amount) {
    return new RequestWithdrawal(
        BUYER_ACTOR, key, "TQUOTE", "sim-recipient", "", new BigDecimal(amount));
  }

  @Test
  void identityHoldSurvivesRollbackAndDualReviewEnablesTheOriginalOrder() throws Exception {
    var request = order(BUYER_ACTOR, "same-order");
    held(request, "COMPLIANCE_IDENTITY_REQUIRED");
    held(request, "COMPLIANCE_IDENTITY_REQUIRED");
    assertThat(sql.queryForObject("SELECT count(*) FROM exchange.compliance_cases", Long.class))
        .isEqualTo(1);
    balance(BUYER, "TQUOTE", "1000", "0");
    assertThat(count("commands")).isZero();
    UUID id = latest(BUYER_ACTOR, "IDENTITY");
    ready(id);
    assertThatThrownBy(() -> reviews.decide(MAKER, id, 1, true, 30, "자기 승인"))
        .hasMessageContaining("DIFFERENT_REVIEWER_REQUIRED");
    assertThatThrownBy(() -> reviews.decide(CHECKER, id, 0, true, 30, "오래된 화면"))
        .hasMessageContaining("CASE_CHANGED");
    reviews.decide(CHECKER, id, 1, true, 30, "다른 담당자 확인");
    var done = run(request);
    assertThat(done.orderId()).isNotNull();
    reviews.block(CHECKER, BUYER_ACTOR, "긴급 신규 접수 차단");
    assertThat(run(request)).isEqualTo(done);
    held(order(BUYER_ACTOR, "new-order"), "COMPLIANCE_BLOCKED");
    assertThat(run(new CancelOrder(BUYER_ACTOR, "cancel", done.orderId())).code())
        .isEqualTo("ORDER_CANCELED");
  }

  @Test
  void unconfirmedEvidenceCannotApproveAndRevocationInvalidatesOldCases() {
    UUID id = cases.prepare(BUYER_ACTOR, "IDENTITY", "ignored", "ignored", null, null);
    reviews.evidence(MAKER, id, 0, proof(id, "UNAVAILABLE", "MATCH"), "조회 불명");
    assertThatThrownBy(() -> reviews.decide(CHECKER, id, 1, true, 30, "추측 승인 금지"))
        .hasMessageContaining("EVIDENCE_NOT_CLEAR");
    ready(id);
    reviews.block(CHECKER, BUYER_ACTOR, "차단");
    reviews.reopen(CHECKER, BUYER_ACTOR, "재확인");
    assertThatThrownBy(() -> reviews.decide(CHECKER, id, 2, true, 30, "과거 자료"))
        .hasMessageContaining("SUBJECT_CHANGED");
    UUID fresh = cases.prepare(BUYER_ACTOR, "IDENTITY", "ignored", "ignored", null, null);
    assertThat(fresh).isNotEqualTo(id);
    approve(fresh);
    assertThat(mapper.readSubject(BUYER_ACTOR).status()).isEqualTo("VERIFIED");
  }

  @Test
  void withdrawalRequiresBoundTransferProofAndRetryCannotChangeDestinationOrAmount()
      throws Exception {
    identity(BUYER_ACTOR);
    var request = withdrawal("transfer", "10");
    held(request, "COMPLIANCE_REVIEW_REQUIRED");
    UUID id = latest(BUYER_ACTOR, "WITHDRAWAL");
    reviews.evidence(MAKER, id, 0, proof(id, "CLEAR", "UNAVAILABLE"), "모의 상대 응답 불명");
    assertThatThrownBy(() -> reviews.decide(CHECKER, id, 1, true, 30, "불명 승인 금지"))
        .hasMessageContaining("EVIDENCE_NOT_CLEAR");
    approve(id);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.compliance_audit WHERE case_id=? AND"
                    + " event='EVIDENCE_PREPARED' AND"
                    + " evidence_snapshot::jsonb->>'travel'='UNAVAILABLE'",
                Long.class,
                id))
        .isEqualTo(1);
    held(withdrawal("transfer", "11"), "COMPLIANCE_REQUEST_CHANGED");
    var result = run(request);
    assertThat(result.code()).isEqualTo("WITHDRAWAL_REQUESTED");
    assertThat(run(request)).isEqualTo(result);
    balance(BUYER, "TQUOTE", "989", "11");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.compliance_audit WHERE event='ADMISSION_ALLOWED'",
                Long.class))
        .isEqualTo(1);
    reviews.block(CHECKER, BUYER_ACTOR, "차단 후 반환은 허용");
    run(new CancelWithdrawal(BUYER_ACTOR, "cancel", result.withdrawalId()));
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  @Test
  void expiredIdentityAndTransferPermissionStayHeld() {
    identity(BUYER_ACTOR);
    held(withdrawal("expiry", "10"), "COMPLIANCE_REVIEW_REQUIRED");
    UUID id = latest(BUYER_ACTOR, "WITHDRAWAL");
    approve(id);
    sql.update(
        "UPDATE exchange.compliance_cases SET valid_until=clock_timestamp()-interval '1 second'"
            + " WHERE id=?",
        id);
    held(withdrawal("expiry", "10"), "COMPLIANCE_REVIEW_REQUIRED");
    sql.update(
        "UPDATE exchange.compliance_subjects SET valid_until=clock_timestamp()-interval '1 second'"
            + " WHERE actor_id=?",
        BUYER_ACTOR);
    held(order(BUYER_ACTOR, "identity-expired"), "COMPLIANCE_IDENTITY_REQUIRED");
  }

  @Test
  void partnerSettlementAndRampUseBusinessVerificationAndSeparateTransferCases() throws Exception {
    var company =
        partners.create(
            MAKER, "compliance-company", 1000, "https://localhost/hook", "local", "모의 회사");
    assertThatThrownBy(() -> partners.issue(MAKER, company.partnerId(), true, true, 30, "새 키"))
        .hasMessageContaining("COMPLIANCE_IDENTITY_REQUIRED");
    assertThat(partners.issue(MAKER, company.partnerId(), true, false, 30, "조회 키").token())
        .isNotBlank();
    identity(company.actorId());
    assertThat(partners.issue(MAKER, company.partnerId(), true, true, 30, "확인 후 키").token())
        .isNotBlank();
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available)"
            + " VALUES(?,'CUSTOMER','TQUOTE',1000)",
        company.accountId());
    settlements.configure(
        MAKER,
        new SettlementService.Policy(
            company.partnerId(),
            "TQUOTE",
            "sim-company",
            "1",
            "1",
            "1000",
            "UTC",
            "23:59:59",
            true,
            "모의 계약"));
    var settle =
        new SettlementTask.Create(company.actorId(), "settle", "TQUOTE", new BigDecimal("10"));
    held(settle, "COMPLIANCE_REVIEW_REQUIRED");
    approve(latest(company.actorId(), "SETTLEMENT"));
    assertThat(run(settle).settlementId()).isNotNull();
    ramps.configure(
        MAKER,
        new RampService.Policy(
            company.partnerId(),
            MARKET,
            SELLER,
            "100",
            "1",
            "2",
            "10000",
            300,
            120,
            "sim-source",
            "sim-beneficiary",
            true,
            true,
            "모의 계약"));
    UUID ramp =
        run(new RampTask.Quote(company.actorId(), "quote", MARKET, "ON", new BigDecimal("101")))
            .rampId();
    var accept =
        new RampTask.Decision(
            company.actorId(), "accept", ramp, null, RampTask.Action.ACCEPT, "모의 수락");
    held(accept, "COMPLIANCE_REVIEW_REQUIRED");
    approve(latest(company.actorId(), "RAMP"));
    assertThat(run(accept).code()).isEqualTo("RAMP_FUNDING");
  }

  @Test
  void auditFailureRollsBackApprovalAndEvidenceCannotContainRawDocuments() {
    UUID id = cases.prepare(BUYER_ACTOR, "IDENTITY", "ignored", "ignored", null, null);
    ready(id);
    sql.execute(
        "CREATE FUNCTION exchange.fail_compliance_test() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN RAISE EXCEPTION 'test'; END $$");
    sql.execute(
        "CREATE TRIGGER fail_compliance_test BEFORE INSERT ON exchange.compliance_audit FOR EACH"
            + " ROW EXECUTE FUNCTION exchange.fail_compliance_test()");
    try {
      assertThatThrownBy(() -> reviews.decide(CHECKER, id, 1, true, 30, "시험"))
          .isInstanceOf(RuntimeException.class);
    } finally {
      sql.execute("DROP TRIGGER fail_compliance_test ON exchange.compliance_audit");
      sql.execute("DROP FUNCTION exchange.fail_compliance_test()");
    }
    assertThat(mapper.readCase(id).status()).isEqualTo("READY");
    assertThat(mapper.readSubject(BUYER_ACTOR).status()).isEqualTo("UNVERIFIED");
    var p =
        new ComplianceReviewService.Evidence(
            "PERSON",
            "actual-document",
            null,
            "CLEAR",
            null,
            "NOT_APPLICABLE",
            null,
            mapper.readCase(id).fingerprint());
    assertThatThrownBy(() -> reviews.evidence(MAKER, id, 1, p, "시험"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> sql.update("DELETE FROM exchange.compliance_audit WHERE case_id=?", id))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void financialAdmissionKeepsSubjectStableUntilCommit() throws Exception {
    identity(BUYER_ACTOR);
    var admitted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var blocking = new CountDownLatch(1);
    var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var financial =
          workers.submit(
              () ->
                  transaction.executeWithoutResult(
                      status -> {
                        gate.identity(
                            BUYER_ACTOR, "lock-check", ComplianceGate.digest("lock-check"));
                        admitted.countDown();
                        try {
                          if (!release.await(5, TimeUnit.SECONDS))
                            throw new IllegalStateException("release timeout");
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                          throw new IllegalStateException(e);
                        }
                      }));
      try {
        assertThat(admitted.await(5, TimeUnit.SECONDS)).isTrue();
        var block =
            workers.submit(
                () -> {
                  blocking.countDown();
                  reviews.block(CHECKER, BUYER_ACTOR, "진행 중 접수 다음에 차단");
                });
        assertThat(blocking.await(5, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> block.get(150, TimeUnit.MILLISECONDS))
            .isInstanceOf(TimeoutException.class);
        release.countDown();
        financial.get(5, TimeUnit.SECONDS);
        block.get(5, TimeUnit.SECONDS);
        assertThat(mapper.readSubject(BUYER_ACTOR).status()).isEqualTo("BLOCKED");
      } finally {
        release.countDown();
      }
    }
  }

  @Test
  void concurrentReviewRecordsOneDecisionAndRoleRevocationIsImmediate() throws Exception {
    UUID id = cases.prepare(BUYER_ACTOR, "IDENTITY", "ignored", "ignored", null, null);
    ready(id);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 8; i++)
        tasks.add(
            pool.submit(
                () -> {
                  try {
                    reviews.decide(CHECKER, id, 1, true, 30, "동시 요청");
                    return true;
                  } catch (org.springframework.web.server.ResponseStatusException e) {
                    return false;
                  }
                }));
      int success = 0;
      for (var task : tasks) if (task.get()) success++;
      assertThat(success).isEqualTo(1);
    }
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", CHECKER);
    assertThatThrownBy(() -> reviews.block(CHECKER, BUYER_ACTOR, "권한 없음"))
        .hasMessageContaining("COMPLIANCE_PERMISSION_REQUIRED");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.compliance_audit WHERE event='APPROVED'",
                Long.class))
        .isEqualTo(1);
  }
}
