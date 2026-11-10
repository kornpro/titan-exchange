package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.withdrawalsecurity.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "titan.withdrawal-security.enabled=true",
      "titan.withdrawal-security.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    })
class WithdrawalSecurityDatabaseTest extends TradingDatabaseSupport {
  @Autowired CustomerOtpService otp;
  @Autowired WithdrawalAddressService addresses;
  @Autowired WithdrawalSecurityMapper mapper;
  @Autowired TradingEngine engine;

  @BeforeEach
  void start() {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules"
            + " VALUES('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
  }

  String enroll(UUID actor) {
    String secret = otp.begin(actor).secret();
    otp.verify(actor, Totp.code(secret, Instant.now().getEpochSecond() / 30), true);
    return secret;
  }

  String next(UUID actor, String secret) {
    // 시험에서만 소비 순번을 되돌려 30초의 실제 기다림을 생략합니다.
    sql.update("UPDATE exchange.customer_otp SET last_step=-1 WHERE actor_id=?", actor);
    return Totp.code(secret, Instant.now().getEpochSecond() / 30);
  }

  UUID add(UUID actor, String secret, String address, String memo) {
    return addresses.add(
        actor,
        new WithdrawalAddressService.Input(
            "TQUOTE", "SIM", address, memo, "내 주소", next(actor, secret)));
  }

  RequestWithdrawal request(String key, String address, String memo) {
    return new RequestWithdrawal(BUYER_ACTOR, key, "TQUOTE", address, memo, new BigDecimal("10"));
  }

  OrderOutcome run(TradingRequest task) throws Exception {
    return engine.submit(task).await(Duration.ofSeconds(5));
  }

  void rejected(RequestWithdrawal task, String code) {
    assertThatThrownBy(() -> run(task))
        .isInstanceOf(ExecutionException.class)
        .hasRootCauseMessage(code);
  }

  void mature(UUID id) {
    sql.update(
        "UPDATE exchange.withdrawal_addresses SET available_at=clock_timestamp()-interval '1"
            + " second' WHERE id=?",
        id);
  }

  @Test
  void enrollmentConfirmationReplayAndLockoutPersistAcrossRollback() {
    var setup = otp.begin(BUYER_ACTOR);
    String encrypted =
        sql.queryForObject(
            "SELECT encrypted_secret FROM exchange.customer_otp WHERE actor_id=?",
            String.class,
            BUYER_ACTOR);
    assertThat(encrypted).startsWith("v1:").doesNotContain(setup.secret());
    assertThatThrownBy(() -> otp.verify(BUYER_ACTOR, "invalid", false))
        .hasMessageContaining("OTP_SETUP_REQUIRED_OR_CLOSED");
    String code = Totp.code(setup.secret(), Instant.now().getEpochSecond() / 30);
    otp.verify(BUYER_ACTOR, code, true);
    assertThatThrownBy(() -> otp.verify(BUYER_ACTOR, code, false))
        .hasMessageContaining("OTP_INVALID_OR_USED");
    var transaction = new TransactionTemplate(transactionManager);
    for (int i = 0; i < 4; i++)
      assertThatThrownBy(
              () -> transaction.executeWithoutResult(s -> otp.verify(BUYER_ACTOR, "bad", false)))
          .hasMessageContaining("OTP_INVALID_OR_USED");
    assertThatThrownBy(() -> otp.verify(BUYER_ACTOR, next(BUYER_ACTOR, setup.secret()), false))
        .hasMessageContaining("OTP_RETRY_AFTER_LOCK");
    assertThat(mapper.lockOtp(BUYER_ACTOR).failures()).isEqualTo(5);
    sql.update(
        "UPDATE exchange.customer_otp SET failure_until=clock_timestamp()-interval '1 second' WHERE"
            + " actor_id=?",
        BUYER_ACTOR);
    otp.verify(BUYER_ACTOR, next(BUYER_ACTOR, setup.secret()), false);
    assertThatThrownBy(() -> otp.begin(BUYER_ACTOR)).hasMessageContaining("OTP_ALREADY_ENABLED");
  }

  @Test
  void onlyConfirmedMatureExactAddressCanReserveAndCommittedRetriesSurviveDeletion()
      throws Exception {
    rejected(request("request", "sim-recipient", "tag"), "WITHDRAWAL_ADDRESS_NOT_ALLOWED");
    String secret = enroll(BUYER_ACTOR);
    UUID id = add(BUYER_ACTOR, secret, "sim-recipient", "tag");
    assertThat(mapper.addresses(BUYER_ACTOR).getFirst().availableAt())
        .isAfter(Instant.now().plusSeconds(86300));
    rejected(request("request", "sim-recipient", "tag"), "WITHDRAWAL_ADDRESS_WAITING");
    balance(BUYER, "TQUOTE", "1000", "0");
    mature(id);
    rejected(request("wrong-tag", "sim-recipient", ""), "WITHDRAWAL_ADDRESS_NOT_ALLOWED");
    var task = request("request", "sim-recipient", "tag");
    var result = run(task);
    assertThat(result.code()).isEqualTo("WITHDRAWAL_REQUESTED");
    balance(BUYER, "TQUOTE", "989", "11");
    addresses.revoke(BUYER_ACTOR, id, next(BUYER_ACTOR, secret));
    engine.stop();
    engine.start();
    assertThat(run(task)).isEqualTo(result);
    rejected(request("new-request", "sim-recipient", "tag"), "WITHDRAWAL_ADDRESS_NOT_ALLOWED");
    run(new CancelWithdrawal(BUYER_ACTOR, "cancel", result.withdrawalId()));
    balance(BUYER, "TQUOTE", "1000", "0");
    UUID replacement = add(BUYER_ACTOR, secret, "sim-recipient", "tag");
    assertThat(replacement).isNotEqualTo(id);
    rejected(request("again", "sim-recipient", "tag"), "WITHDRAWAL_ADDRESS_WAITING");
    assertThat(
            mapper.events(BUYER_ACTOR, Long.MAX_VALUE).stream()
                .filter(e -> e.event().equals("ADDRESS_CHECK_PASSED"))
                .count())
        .isEqualTo(1);
  }

  @Test
  void ownershipNetworkAndAddressCountCannotBeBypassed() {
    String buyer = enroll(BUYER_ACTOR), seller = enroll(SELLER_ACTOR);
    UUID id = add(SELLER_ACTOR, seller, "sim-other", "");
    mature(id);
    rejected(request("other", "sim-other", ""), "WITHDRAWAL_ADDRESS_NOT_ALLOWED");
    assertThatThrownBy(() -> addresses.revoke(BUYER_ACTOR, id, next(BUYER_ACTOR, buyer)))
        .hasMessageContaining("ADDRESS_NOT_FOUND");
    assertThatThrownBy(
            () ->
                addresses.add(
                    BUYER_ACTOR,
                    new WithdrawalAddressService.Input(
                        "TQUOTE",
                        "BITCOIN_REGTEST",
                        "sim-wrong",
                        "",
                        "주소",
                        next(BUYER_ACTOR, buyer))))
        .isInstanceOf(IllegalArgumentException.class);
    UUID own = add(BUYER_ACTOR, buyer, "sim-own", "");
    assertThatThrownBy(() -> add(BUYER_ACTOR, buyer, "sim-own", ""))
        .hasMessageContaining("ADDRESS_ALREADY_REGISTERED");
    for (int i = 1; i < 20; i++) add(BUYER_ACTOR, buyer, "sim-" + i, "");
    assertThatThrownBy(() -> add(BUYER_ACTOR, buyer, "sim-over", ""))
        .hasMessageContaining("ADDRESS_LIMIT_REACHED");
    assertThat(addresses.list(BUYER_ACTOR)).hasSize(20);
    assertThat(addresses.list(SELLER_ACTOR)).hasSize(1);
  }

  @Test
  void expiredSetupCannotEnableAndReissuingDoesNotResetFailures() {
    var setup = otp.begin(BUYER_ACTOR);
    assertThatThrownBy(() -> otp.begin(BUYER_ACTOR)).hasMessageContaining("OTP_SETUP_WAIT");
    assertThatThrownBy(() -> otp.verify(BUYER_ACTOR, "bad", true))
        .hasMessageContaining("OTP_INVALID_OR_USED");
    sql.update(
        "UPDATE exchange.customer_otp SET expires_at=clock_timestamp()-interval '1"
            + " second',created_at=clock_timestamp()-interval '61 seconds' WHERE actor_id=?",
        BUYER_ACTOR);
    assertThatThrownBy(
            () ->
                otp.verify(
                    BUYER_ACTOR,
                    Totp.code(setup.secret(), Instant.now().getEpochSecond() / 30),
                    true))
        .hasMessageContaining("OTP_SETUP_REQUIRED_OR_CLOSED");
    otp.begin(BUYER_ACTOR);
    assertThat(mapper.lockOtp(BUYER_ACTOR).failures()).isEqualTo(1);
  }

  @Test
  void concurrentSameOtpCanAuthorizeOnlyOneChange() throws Exception {
    String secret = enroll(BUYER_ACTOR);
    String code = next(BUYER_ACTOR, secret);
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 8; i++)
        results.add(
            workers.submit(
                () -> {
                  try {
                    otp.verify(BUYER_ACTOR, code, false);
                    return true;
                  } catch (CustomerOtpService.Rejected error) {
                    return false;
                  }
                }));
      int accepted = 0;
      for (var result : results) if (result.get(5, TimeUnit.SECONDS)) accepted++;
      assertThat(accepted).isEqualTo(1);
    }
  }

  @Test
  void auditFailureRollsBackAddressButNotConsumedOtp() {
    String secret = enroll(BUYER_ACTOR);
    sql.execute(
        "CREATE FUNCTION exchange.test_address_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " IF NEW.event='ADDRESS_REGISTERED' THEN RAISE EXCEPTION 'test'; END IF; RETURN NEW;"
            + " END $$");
    sql.execute(
        "CREATE TRIGGER test_address_audit BEFORE INSERT ON exchange.withdrawal_security_events FOR"
            + " EACH ROW EXECUTE FUNCTION exchange.test_address_audit()");
    String code = next(BUYER_ACTOR, secret);
    try {
      assertThatThrownBy(
              () ->
                  addresses.add(
                      BUYER_ACTOR,
                      new WithdrawalAddressService.Input(
                          "TQUOTE", "SIM", "sim-one", "", "주소", code)))
          .isInstanceOf(RuntimeException.class);
      assertThat(addresses.list(BUYER_ACTOR)).isEmpty();
      assertThatThrownBy(() -> otp.verify(BUYER_ACTOR, code, false))
          .hasMessageContaining("OTP_INVALID_OR_USED");
    } finally {
      sql.execute("DROP TRIGGER test_address_audit ON exchange.withdrawal_security_events");
      sql.execute("DROP FUNCTION exchange.test_address_audit()");
    }
    assertThatThrownBy(
            () ->
                sql.update(
                    "DELETE FROM exchange.withdrawal_security_events WHERE actor_id=?",
                    BUYER_ACTOR))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void addressRemovalWaitsForFinancialAdmissionCommit() throws Exception {
    String secret = enroll(BUYER_ACTOR);
    UUID id = add(BUYER_ACTOR, secret, "sim-one", "");
    mature(id);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var deleting = new CountDownLatch(1);
    var transaction = new TransactionTemplate(transactionManager);
    String code = next(BUYER_ACTOR, secret);
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var financial =
          workers.submit(
              () ->
                  transaction.executeWithoutResult(
                      s -> {
                        addresses.requireAllowed(request("locked", "sim-one", ""));
                        entered.countDown();
                        try {
                          if (!release.await(5, TimeUnit.SECONDS))
                            throw new IllegalStateException("timeout");
                        } catch (InterruptedException e) {
                          throw new IllegalStateException(e);
                        }
                      }));
      try {
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var deletion =
            workers.submit(
                () -> {
                  deleting.countDown();
                  addresses.revoke(BUYER_ACTOR, id, code);
                });
        assertThat(deleting.await(5, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> deletion.get(150, TimeUnit.MILLISECONDS))
            .isInstanceOf(TimeoutException.class);
        release.countDown();
        financial.get(5, TimeUnit.SECONDS);
        deletion.get(5, TimeUnit.SECONDS);
        assertThat(addresses.list(BUYER_ACTOR)).isEmpty();
      } finally {
        release.countDown();
      }
    }
  }
}
