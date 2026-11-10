package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.titanexchange.matching.Side;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {"titan.admin.enabled=true", "titan.trading.response-wait-millis=100"})
class AdminDatabaseTest extends TradingDatabaseSupport {
  private static final UUID ADMIN = uuid(71);
  private static final UUID PRINCIPAL = uuid(72);
  @Autowired WebApplicationContext context;

  @org.springframework.test.context.bean.override.convention.TestBean(
      name = "adminClients",
      methodName = "testAdminClients")
  ClientRegistrationRepository clients;

  MockMvc web;

  static ClientRegistrationRepository testAdminClients() {
    var client =
        ClientRegistration.withRegistrationId("admin")
            .clientId("admin-test")
            .clientSecret("test-only")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/admin")
            .scope("openid")
            .authorizationUri("https://login.test/authorize")
            .tokenUri("https://login.test/token")
            .jwkSetUri("https://login.test/keys")
            .issuerUri("https://login.test")
            .build();
    return new InMemoryClientRegistrationRepository(client);
  }

  @Test
  void financialRecoveryRequiresSuperadminAndCsrf() throws Exception {
    web.perform(get("/admin/financial-replay/archives").with(login())).andExpect(status().isOk());
    web.perform(
            post("/admin/financial-replay/archives/rotate")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content("{}"))
        .andExpect(status().isForbidden());
    web.perform(
            post("/admin/replay/financial/archives/rotate")
                .with(login())
                .with(csrf())
                .param("requestId", UUID.randomUUID().toString())
                .param("expectedSequence", "0")
                .param("reason", "교체"))
        .andExpect(status().isForbidden());
    web.perform(get("/admin/financial-replay")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/financial-replay").with(login())).andExpect(status().isConflict());
    web.perform(get("/admin/replay/financial").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("잔고·응답 복구")));
    String reason = "{\"reason\":\"기준 잔고 확인\"}";
    web.perform(
            post("/admin/financial-replay/checkpoint")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(reason))
        .andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='SUPERADMIN'",
        ADMIN);
    web.perform(
            post("/admin/financial-replay/checkpoint")
                .with(login())
                .contentType("application/json")
                .content(reason))
        .andExpect(status().isForbidden());
    web.perform(
            post("/admin/financial-replay/checkpoint")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(reason))
        .andExpect(status().isOk());
    web.perform(get("/admin/financial-replay").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("MATCH"));
    web.perform(
            post("/admin/financial-replay/restore")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(
                    "{\"requestId\":\""
                        + UUID.randomUUID()
                        + "\",\"expectedSequence\":0,\"reason\":\"복구\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("RESTORED"));
    web.perform(get("/admin/replay/financial").param("compare", "true").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("MATCH")));
    web.perform(
            post("/admin/replay/financial/checkpoint")
                .with(login())
                .with(csrf())
                .param("reason", "재시도"))
        .andExpect(status().isOk());
    web.perform(
            post("/admin/replay/financial/restore")
                .with(login())
                .param("requestId", UUID.randomUUID().toString())
                .param("expectedSequence", "0")
                .param("reason", "복구"))
        .andExpect(status().isForbidden());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/financial-replay/history").with(login()))
        .andExpect(status().isForbidden());
    web.perform(get("/admin/balance-decision/1").with(login())).andExpect(status().isForbidden());
  }

  @Test
  void compliancePagesProtectEvidenceAndRequireSeparateReviewer() throws Exception {
    var cases = context.getBean(com.titanexchange.compliance.ComplianceCases.class);
    var review = context.getBean(com.titanexchange.compliance.ComplianceReviewService.class);
    var mapper = context.getBean(com.titanexchange.compliance.ComplianceMapper.class);
    UUID id = cases.prepare(BUYER_ACTOR, "IDENTITY", "ignored", "ignored", null, null);
    web.perform(get("/admin/compliance").with(login())).andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='COMPLIANCE_ANALYST'",
        ADMIN);
    web.perform(get("/admin/compliance").with(login())).andExpect(status().isOk());
    web.perform(get("/admin/compliance/review/" + id).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("모의 확인 자료 준비")));
    web.perform(get("/admin/compliance/cases/" + id).with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.policyVersion").value("SIM-IDENTITY-TRANSFER-v1"));
    var proof =
        new com.titanexchange.compliance.ComplianceReviewService.Evidence(
            "PERSON",
            "sim-proof",
            null,
            "CLEAR",
            null,
            "NOT_APPLICABLE",
            null,
            mapper.readCase(id).fingerprint());
    String input =
        new tools.jackson.databind.json.JsonMapper()
            .writeValueAsString(
                new com.titanexchange.compliance.ComplianceController.EvidenceRequest(
                    0, proof, "모의 자료"));
    web.perform(
            post("/admin/compliance/cases/" + id + "/evidence")
                .with(login())
                .contentType("application/json")
                .content(input))
        .andExpect(status().isForbidden());
    web.perform(
            post("/admin/compliance/cases/" + id + "/evidence")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(input))
        .andExpect(status().isOk());
    web.perform(
            post("/admin/compliance/cases/" + id + "/decision")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(
                    "{\"revision\":1,\"approve\":true,\"validMinutes\":30,\"reason\":\"test\"}"))
        .andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='COMPLIANCE_REVIEWER'",
        ADMIN);
    web.perform(
            post("/admin/compliance/cases/" + id + "/decision")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(
                    "{\"revision\":1,\"approve\":true,\"validMinutes\":30,\"reason\":\"test\"}"))
        .andExpect(status().isConflict());
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.compliance_audit WHERE event='EVIDENCE_VIEWED'",
                Long.class))
        .isGreaterThanOrEqualTo(2);
    web.perform(get("/admin/compliance/cases/" + id + "/history").with(login()))
        .andExpect(status().isOk());
    web.perform(
            get("/admin/compliance/cases")
                .with(login())
                .param("from", "2026-01-01T00:00:00Z")
                .param("to", "2026-03-01T00:00:00Z"))
        .andExpect(status().isBadRequest());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/compliance/cases/" + id).with(login()))
        .andExpect(status().isForbidden());
  }

  @Test
  void capacityPlanningRequiresCurrentPermissionAndDoesNotChangeMoney() throws Exception {
    var before = sql.queryForList("SELECT * FROM exchange.balances ORDER BY account_id,asset_code");
    String input =
        java.nio.file.Files.readString(java.nio.file.Path.of("dev/scale/assumptions.json"));
    web.perform(get("/admin/capacity")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/capacity").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("증설 가정 계산")));
    web.perform(get("/admin/capacity/inventory").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("AVAILABLE"))
        .andExpect(jsonPath("$.partitions.length()").value(18));
    web.perform(
            post("/admin/capacity/plan")
                .with(login())
                .contentType("application/json")
                .content(input))
        .andExpect(status().isForbidden());
    web.perform(
            post("/admin/capacity/plan")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(input))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UNMEASURED"));
    web.perform(
            post("/admin/capacity/calculate")
                .with(login())
                .with(csrf())
                .param("assumptions", input))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("1448.393 GiB")));
    assertThat(sql.queryForList("SELECT * FROM exchange.balances ORDER BY account_id,asset_code"))
        .isEqualTo(before);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/capacity/inventory").with(login())).andExpect(status().isForbidden());
    web.perform(
            post("/admin/capacity/plan")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(input))
        .andExpect(status().isForbidden());
  }

  @Test
  void engineTimingsRequireCurrentOrderReadPermission() throws Exception {
    web.perform(get("/admin/engine/failover")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/engine/failover").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.engine.state").value("STOPPED"));
    web.perform(get("/admin/engine/timings")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/engine/timings").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("STOPPED"))
        .andExpect(jsonPath("$.timings.queueWait.count").isNumber());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/engine/timings").with(login())).andExpect(status().isForbidden());
    web.perform(get("/admin/engine/failover").with(login())).andExpect(status().isForbidden());
  }

  @Test
  void matchingRangePageAndApiRequireReadPermission() throws Exception {
    web.perform(get("/admin/replay/matching")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/replay/matching").with(login()))
        .andExpect(status().isOk())
        .andExpect(model().attributeDoesNotExist("batch"));
    var page =
        web.perform(
                get("/admin/replay/matching")
                    .with(login())
                    .param("from", "1")
                    .param("through", "2"))
            .andExpect(status().isOk())
            .andReturn();
    assertThat(page.getResponse().getContentAsString()).contains("기록 부족", "명령 없음");
    web.perform(
            get("/admin/matching-replay/range")
                .with(login())
                .param("from", "1")
                .param("through", "2"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("INCOMPLETE"))
        .andExpect(jsonPath("$.rows[0].sequence").value(1));
    web.perform(get("/admin/replay/matching").with(login()).param("from", "1"))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/matching-replay/range")
                .with(login())
                .param("from", "1")
                .param("through", "101"))
        .andExpect(status().isBadRequest());
    var chainPage =
        web.perform(
                get("/admin/replay/matching")
                    .with(login())
                    .param("from", "1")
                    .param("through", "2")
                    .param("chain", "true"))
            .andExpect(status().isOk())
            .andExpect(model().attributeExists("chainResult"))
            .andReturn();
    assertThat(chainPage.getResponse().getContentAsString()).contains("중단한 순번");
    web.perform(
            get("/admin/matching-replay/chain")
                .with(login())
                .param("from", "1")
                .param("through", "2"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("COMMAND_NOT_FOUND"));
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(
            get("/admin/matching-replay/chain")
                .with(login())
                .param("from", "1")
                .param("through", "2"))
        .andExpect(status().isForbidden());
    web.perform(get("/admin/replay/matching").with(login())).andExpect(status().isForbidden());
    web.perform(
            get("/admin/matching-replay/range")
                .with(login())
                .param("from", "1")
                .param("through", "2"))
        .andExpect(status().isForbidden());
  }

  @Test
  void orderReplayRequiresOrderReadPermission() throws Exception {
    web.perform(get("/admin/order-replay")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/order-replay").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("NOT_INITIALIZED"));
    sql.update(
        "INSERT INTO exchange.order_replay_snapshot(id,sequence,body,checksum)"
            + " VALUES(1,0,'[]','damaged')");
    web.perform(get("/admin/order-replay").with(login()))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.status").value("REPLAY_UNAVAILABLE"));
    web.perform(get("/admin/order-replay/snapshots/0/compare"))
        .andExpect(status().is3xxRedirection());
    web.perform(get("/admin/order-replay/snapshots/0/compare").with(login()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.status").value("REPLAY_SNAPSHOT_NOT_FOUND"));
    web.perform(get("/admin/order-replay/snapshots/-1/compare").with(login()))
        .andExpect(status().isBadRequest());
    web.perform(get("/admin/matching-replay/1").with(login())).andExpect(status().isNotFound());
    web.perform(get("/admin/matching-replay/0").with(login())).andExpect(status().isBadRequest());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/matching-replay/1").with(login())).andExpect(status().isForbidden());

    web.perform(get("/admin/order-replay").with(login())).andExpect(status().isForbidden());
    web.perform(get("/admin/order-replay/snapshots/0/compare").with(login()))
        .andExpect(status().isForbidden());
  }

  @Autowired com.titanexchange.replay.OrderReplayService orderReplay;

  @Test
  void replayPageRendersComparisonAndSubmitsProtectedRecovery() throws Exception {
    web.perform(get("/admin/replay")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/replay").with(login()))
        .andExpect(status().isOk())
        .andExpect(view().name("admin/replay"))
        .andExpect(model().attributeDoesNotExist("comparison"));
    orderReplay.initialize();
    place(BUYER_ACTOR, "page-restore", Side.BUY, "100", "1");
    orderReplay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "교체");
    sql.update("UPDATE exchange.order_replay_snapshot SET checksum='damaged'");
    web.perform(get("/admin/replay").param("compare", "true").with(login()))
        .andExpect(status().isServiceUnavailable())
        .andExpect(model().attributeExists("problem"));
    var viewer =
        web.perform(
                get("/admin/replay").param("compare", "true").param("source", "0").with(login()))
            .andExpect(status().isOk())
            .andReturn();
    assertThat(viewer.getResponse().getContentAsString()).doesNotContain("현재 기준점 복구 요청");
    String id = UUID.randomUUID().toString();
    var restore =
        post("/admin/replay/restore")
            .param("requestId", id)
            .param("sourceSequence", "0")
            .param("expectedSequence", "1")
            .param("reason", "<script>unsafe</script>");
    web.perform(restore.with(login()).with(csrf())).andExpect(status().isForbidden());
    grantBalanceRun();
    var operator =
        web.perform(
                get("/admin/replay").param("compare", "true").param("source", "0").with(login()))
            .andExpect(status().isOk())
            .andReturn();
    assertThat(operator.getResponse().getContentAsString())
        .contains("현재 기준점 복구 요청", "name=\"_csrf\"");
    web.perform(
            post("/admin/replay/restore")
                .with(login())
                .param("requestId", id)
                .param("sourceSequence", "0")
                .param("expectedSequence", "1")
                .param("reason", "복구"))
        .andExpect(status().isForbidden());
    web.perform(restore.with(login()).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(view().name("admin/replay-result"))
        .andExpect(model().attributeExists("result"));
    web.perform(restore.with(login()).with(csrf())).andExpect(status().isOk());
    assertThat(count("order_replay_snapshot_restorations")).isEqualTo(1);
    var history =
        web.perform(get("/admin/replay").with(login())).andExpect(status().isOk()).andReturn();
    assertThat(history.getResponse().getContentAsString())
        .contains("&lt;script&gt;unsafe&lt;/script&gt;")
        .doesNotContain("<script>unsafe</script>");
    web.perform(get("/admin/replay").with(login()).param("compare", "true").param("source", "99"))
        .andExpect(status().isNotFound());
    web.perform(post("/admin/replay/restore").with(login()).with(csrf()).param("requestId", id))
        .andExpect(status().isBadRequest());
    web.perform(
            post("/admin/replay/restore")
                .with(login())
                .with(csrf())
                .param("requestId", UUID.randomUUID().toString())
                .param("sourceSequence", "0")
                .param("expectedSequence", "2")
                .param("reason", "오래된 비교 결과"))
        .andExpect(status().isConflict())
        .andExpect(model().attributeDoesNotExist("retry"));
    sql.update("UPDATE exchange.order_replay_journal SET checksum='damaged'");
    String retryId = UUID.randomUUID().toString();
    var retryPage =
        web.perform(
                post("/admin/replay/restore")
                    .with(login())
                    .with(csrf())
                    .param("requestId", retryId)
                    .param("sourceSequence", "0")
                    .param("expectedSequence", "1")
                    .param("reason", "재확인"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(model().attribute("retry", true))
            .andReturn();
    assertThat(retryPage.getResponse().getContentAsString()).contains(retryId, "같은 요청으로 재확인");
    assertThat(count("order_replay_snapshot_restorations")).isEqualTo(1);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/replay").with(login())).andExpect(status().isForbidden());
  }

  @Test
  void snapshotRestoreRequiresPermissionCsrfAndExplicitSequences() throws Exception {
    orderReplay.initialize();
    place(BUYER_ACTOR, "restore", Side.BUY, "100", "1");
    orderReplay.replaceSnapshot(ADMIN, UUID.randomUUID(), 1, "교체");
    sql.update("UPDATE exchange.order_replay_snapshot SET checksum='damaged'");
    String endpoint = "/admin/order-replay/snapshot/restore";
    String body =
        "{\"requestId\":\""
            + UUID.randomUUID()
            + "\",\"sourceSequence\":0,\"expectedSequence\":1,\"reason\":\"복구\"}";
    web.perform(
            post(endpoint).with(login()).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    grantBalanceRun();
    web.perform(post(endpoint).with(login()).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    web.perform(
            post(endpoint)
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(body.replace("\"sourceSequence\":0,", "")))
        .andExpect(status().isBadRequest());
    web.perform(
            post(endpoint).with(login()).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("RESTORED"));
    web.perform(get("/admin/order-replay/restorations").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].sourceSequence").value(0));
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/order-replay/restorations").with(login()))
        .andExpect(status().isForbidden());
  }

  @Test
  void snapshotRotationRequiresWritePermissionCsrfAndValidRequest() throws Exception {
    orderReplay.initialize();
    place(BUYER_ACTOR, "rotation", Side.BUY, "100", "1");
    String body =
        "{\"requestId\":\""
            + UUID.randomUUID()
            + "\",\"expectedSequence\":1,\"reason\":\"검증 후 교체\"}";
    web.perform(
            post("/admin/order-replay/snapshot")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(body))
        .andExpect(status().isForbidden());
    grantBalanceRun(); // OPERATOR 역할에는 전용 Snapshot 쓰기 권한도 있습니다.
    web.perform(
            post("/admin/order-replay/snapshot")
                .with(login())
                .contentType("application/json")
                .content(body))
        .andExpect(status().isForbidden());
    web.perform(
            post("/admin/order-replay/snapshot")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.snapshotSequence").value(1));
    web.perform(
            post("/admin/order-replay/snapshot")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.snapshotSequence").value(1));
    web.perform(get("/admin/order-replay/snapshots/0/compare").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.snapshotSequence").value(0))
        .andExpect(jsonPath("$.status").value("MATCH"));
    web.perform(get("/admin/order-replay/snapshots").with(login()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].nextSequence").value(1));
    web.perform(
            post("/admin/order-replay/snapshot")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(body.replace("검증 후 교체", " ")))
        .andExpect(status().isBadRequest());
    web.perform(
            post("/admin/order-replay/snapshot")
                .with(login())
                .with(csrf())
                .contentType("application/json")
                .content(body.replace("검증 후 교체", "다른 이유")))
        .andExpect(status().isConflict());
    assertThat(count("order_replay_snapshot_history")).isEqualTo(1);
  }

  @Test
  void kafkaStatusRendersAndRequiresOrderRead() throws Exception {
    web.perform(get("/admin/kafka/retention")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/kafka/retention").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("정리 미리보기")));
    web.perform(get("/admin/kafka")).andExpect(status().is3xxRedirection());
    web.perform(get("/admin/kafka").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("Kafka 전달 현황")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("현재 DB에 발송 대기가 없습니다")));
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/kafka").with(login())).andExpect(status().isForbidden());
    web.perform(get("/admin/kafka/retention").with(login())).andExpect(status().isForbidden());
  }

  @BeforeEach
  void admin() {
    web = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','https://login.test','operator')",
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'운영 담당자')",
        ADMIN,
        PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='VIEWER'",
        ADMIN);
  }

  OidcLoginRequestPostProcessor login() {
    return oidcLogin()
        .clientRegistration(clients.findByRegistrationId("admin"))
        .idToken(token -> token.issuer("https://login.test").subject("operator"));
  }

  @Autowired com.titanexchange.reconciliation.BalanceRunService balanceRuns;
  @Autowired com.titanexchange.reconciliation.BalanceRunMapper balanceReports;

  void grantBalanceRun() {
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='OPERATOR'",
        ADMIN);
  }

  @Autowired com.titanexchange.reconciliation.BalanceBatchService scheduledChecks;
  @Autowired com.titanexchange.reconciliation.BalanceBatchMapper scheduledReports;

  @Autowired com.titanexchange.reconciliation.BalanceOverviewService balanceOverview;

  @Autowired com.titanexchange.reconciliation.BalanceIssueNoteService issueNotes;
  @Autowired com.titanexchange.reconciliation.BalanceIssueNoteMapper issueNoteMapper;

  UUID noteTarget() {
    scheduledChecks.tick(3600);
    var id = UUID.fromString(scheduledReports.running().id());
    for (int i = 0; i < 5; i++) scheduledChecks.tick(3600);
    return id;
  }

  void grantIssueNotes() {
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='OPERATOR'",
        ADMIN);
  }

  @Test
  void issueNotesRequirePermissionAndCsrfEscapeTextAndNeverChangeEvidence() throws Exception {
    var batch = noteTarget();
    var request = UUID.randomUUID();
    var before = issueNoteMapper.issue(batch.toString(), BUYER.toString(), "TQUOTE");
    String text = "확인 <script>alert(1)</script>\n원장 담당자와 대조 예정";
    String path = "/admin/reconciliation/issue/notes";
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", request.toString())
                .param("kind", "ACKNOWLEDGED")
                .param("memo", text))
        .andExpect(status().isForbidden());
    grantIssueNotes();
    web.perform(
            post(path)
                .with(login())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", request.toString())
                .param("kind", "ACKNOWLEDGED")
                .param("memo", text))
        .andExpect(status().isForbidden());
    for (int i = 0; i < 2; i++)
      web.perform(
              post(path)
                  .with(login())
                  .with(csrf())
                  .param("batchId", batch.toString())
                  .param("accountId", BUYER.toString())
                  .param("asset", "TQUOTE")
                  .param("requestId", request.toString())
                  .param("kind", "ACKNOWLEDGED")
                  .param("memo", text))
          .andExpect(status().is3xxRedirection());
    var rows = issueNoteMapper.history(batch.toString(), BUYER.toString(), "TQUOTE", 0);
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst().adminId()).isEqualTo(ADMIN.toString());
    assertThat(rows.getFirst().memo()).isEqualTo(text);
    assertThat(issueNoteMapper.issue(batch.toString(), BUYER.toString(), "TQUOTE"))
        .isEqualTo(before);
    web.perform(
            get("/admin/reconciliation/issue")
                .with(login())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<script>"))));
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", request.toString())
                .param("kind", "ACKNOWLEDGED")
                .param("memo", "변경"))
        .andExpect(status().isConflict());
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", UUID.randomUUID().toString())
                .param("kind", "ACTION_NOTE")
                .param("memo", " "))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/reconciliation/issue")
                .with(login())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TBASE"))
        .andExpect(status().isNotFound());
    sql.update("UPDATE exchange.admins SET enabled=false WHERE id=?", ADMIN);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> issueNotes.add(ADMIN, request, batch, BUYER, "TQUOTE", "ACKNOWLEDGED", text))
        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  }

  @Test
  void concurrentIssueNoteRequestsReturnOneRecordAndRejectChangedTarget() throws Exception {
    var batch = noteTarget();
    grantIssueNotes();
    var request = UUID.randomUUID();
    try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var start = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.Callable<Long> task =
          () -> {
            start.await();
            return issueNotes
                .add(ADMIN, request, batch, BUYER, "TQUOTE", "ACTION_NOTE", "조치 확인")
                .id();
          };
      var a = executor.submit(task);
      var b = executor.submit(task);
      start.countDown();
      assertThat(a.get(10, java.util.concurrent.TimeUnit.SECONDS))
          .isEqualTo(b.get(10, java.util.concurrent.TimeUnit.SECONDS));
    }
    assertThat(issueNoteMapper.history(batch.toString(), BUYER.toString(), "TQUOTE", 0)).hasSize(1);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> issueNotes.add(ADMIN, request, batch, SELLER, "TBASE", "ACTION_NOTE", "조치 확인"))
        .isInstanceOf(com.titanexchange.reconciliation.BalanceIssueNoteService.Conflict.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                issueNotes.add(
                    ADMIN, UUID.randomUUID(), batch, BUYER, "TBASE", "ACTION_NOTE", "조치 확인"))
        .isInstanceOf(com.titanexchange.reconciliation.BalanceIssueNoteService.MissingIssue.class);
  }

  @Test
  void issueNoteHistoryUsesFiftyRowCursorAndRejectsInvalidPosition() throws Exception {
    var batch = noteTarget();
    grantIssueNotes();
    issueNotes.add(ADMIN, UUID.randomUUID(), batch, BUYER, "TQUOTE", "ACKNOWLEDGED", "확인");
    sql.execute(
        "INSERT INTO"
            + " exchange.balance_issue_notes(admin_id,request_id,batch_id,account_id,asset_code,kind,memo,created_at,root_uuid,uuid)"
            + " SELECT"
            + " admin_id,gen_random_uuid(),batch_id,account_id,asset_code,kind,memo,created_at,root_uuid,uuid"
            + " FROM exchange.balance_issue_notes CROSS JOIN generate_series(1,50)");
    var rows = issueNoteMapper.history(batch.toString(), BUYER.toString(), "TQUOTE", 0);
    assertThat(rows).hasSize(51);
    var next =
        issueNoteMapper.history(batch.toString(), BUYER.toString(), "TQUOTE", rows.get(49).id());
    assertThat(next).hasSize(1);
    assertThat(next.getFirst().id()).isEqualTo(rows.get(50).id());
    web.perform(
            get("/admin/reconciliation/issue")
                .with(login())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("다음 50건")));
    web.perform(
            get("/admin/reconciliation/issue")
                .with(login())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("afterId", "-1"))
        .andExpect(status().isBadRequest());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(
            get("/admin/reconciliation/issue")
                .with(login())
                .param("batchId", batch.toString())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE"))
        .andExpect(status().isForbidden());
  }

  @Test
  void failedIssueNoteSaveLeavesNoRecordAndRetryWorks() {
    var batch = noteTarget();
    grantIssueNotes();
    var request = UUID.randomUUID();
    sql.execute(
        "CREATE FUNCTION exchange.reject_issue_note() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test write failure'; END $$");
    sql.execute(
        "CREATE TRIGGER reject_issue_note BEFORE INSERT ON exchange.balance_issue_notes FOR EACH"
            + " ROW EXECUTE FUNCTION exchange.reject_issue_note()");
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> issueNotes.add(ADMIN, request, batch, BUYER, "TQUOTE", "ACTION_NOTE", "조치 메모"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(issueNoteMapper.request(ADMIN.toString(), request.toString())).isNull();
    } finally {
      sql.execute("DROP TRIGGER reject_issue_note ON exchange.balance_issue_notes");
      sql.execute("DROP FUNCTION exchange.reject_issue_note()");
    }
    assertThat(issueNotes.add(ADMIN, request, batch, BUYER, "TQUOTE", "ACTION_NOTE", "조치 메모"))
        .isNotNull();
  }

  @Test
  void homeShowsUnknownStalledAndResumedProgressWithoutCallingOldResultsHealthy() throws Exception {
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("종료된 점검 이력이 없습니다")));
    scheduledChecks.tick(3600);
    var batch = scheduledReports.running();
    sql.update(
        "UPDATE exchange.balance_check_batches SET started_at=clock_timestamp()-interval '1"
            + " day',last_progress_at=clock_timestamp()-interval '10 minutes'");
    assertThat(balanceOverview.read().stalled()).isTrue();
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("진행 정체 의심:")));
    scheduledChecks.tick(3600);
    assertThat(balanceOverview.read().stalled()).isFalse();
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("진행 정체 의심:"))));
    for (int i = 0; i < 5; i++) scheduledChecks.tick(3600);
    var summary = balanceOverview.read();
    assertThat(summary.running()).isNull();
    assertThat(summary.completed().id()).isEqualTo(batch.id());
    assertThat(summary.completed().mismatchCount()).isEqualTo(2);
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("확인이 필요한 항목")));
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("잔고 점검 운영 요약"))));
  }

  @Test
  void overviewUsesStartedTimeOnlyWhenOldProgressIsUnknownAndFailsClosedOnReadError()
      throws Exception {
    scheduledChecks.tick(3600);
    sql.update(
        "UPDATE exchange.balance_check_batches SET started_at=clock_timestamp()-interval '1"
            + " day',last_progress_at=NULL");
    assertThat(balanceOverview.read().stalled()).isTrue();
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("시작 시각을 기준으로 추정")));
    sql.execute(
        "ALTER TABLE exchange.balance_check_batches RENAME TO unavailable_balance_check_batches");
    try {
      web.perform(get("/admin").with(login()))
          .andExpect(status().isServiceUnavailable())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("점검 상태를 읽지 못했습니다")));
    } finally {
      sql.execute(
          "ALTER TABLE exchange.unavailable_balance_check_batches RENAME TO balance_check_batches");
    }
  }

  @Test
  void scheduledBalancePagesShowIncompleteMismatchAndFailedStatesWithReadPermission()
      throws Exception {
    web.perform(get("/admin/reconciliation/batches").with(login())).andExpect(status().isOk());
    scheduledChecks.tick(3600);
    var batch = scheduledReports.running();
    web.perform(get("/admin/reconciliation/batch").param("id", batch.id()).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("전체 판정 미완료")));
    for (int i = 0; i < 5; i++) scheduledChecks.tick(3600);
    web.perform(get("/admin/reconciliation/batch").param("id", batch.id()).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("잔고 불일치")));
    web.perform(
            get("/admin/reconciliation/batch")
                .param("id", UUID.randomUUID().toString())
                .with(login()))
        .andExpect(status().isNotFound());
    web.perform(
            get("/admin/reconciliation/batch")
                .param("id", batch.id())
                .param("afterAsset", "TBASE")
                .with(login()))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/reconciliation/batches")
                .param("from", "2026-01-01T00:00:00Z")
                .param("to", "2026-03-01T00:00:00Z")
                .with(login()))
        .andExpect(status().isBadRequest());
    web.perform(get("/admin/reconciliation/batches").with(jwt())).andExpect(status().isForbidden());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/reconciliation/batch").param("id", batch.id()).with(login()))
        .andExpect(status().isForbidden());
  }

  @Test
  void savedBalanceReportPreservesEvidenceAndRequiresPermissionAndCsrf() throws Exception {
    var requestId = UUID.randomUUID();
    var path = "/admin/reconciliation/balance/runs";
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", requestId.toString()))
        .andExpect(status().isForbidden());
    grantBalanceRun();
    web.perform(
            post(path)
                .with(login())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", requestId.toString()))
        .andExpect(status().isForbidden());
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("requestId", requestId.toString()))
        .andExpect(status().is3xxRedirection());
    var saved = balanceReports.request(ADMIN, requestId);
    assertThat(saved.passed()).isFalse();
    assertThat(saved.actualAvailable()).isEqualByComparingTo("1000");
    sql.update(
        "UPDATE exchange.balances SET available=0 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    assertThat(balanceRuns.save(ADMIN, requestId, BUYER, "TQUOTE").id()).isEqualTo(saved.id());
    assertThat(balanceReports.find(UUID.fromString(saved.id())).actualAvailable())
        .isEqualByComparingTo("1000");
    web.perform(get("/admin/reconciliation/balance/run").with(login()).param("id", saved.id()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("저장된 과거 점검 결과")));
    web.perform(
            get(path).with(login()).param("accountId", BUYER.toString()).param("asset", "TQUOTE"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString(saved.id())));
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("accountId", BUYER.toString())
                .param("asset", "TBASE")
                .param("requestId", requestId.toString()))
        .andExpect(status().isConflict());
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.balance_reconciliation_runs", Long.class))
        .isEqualTo(1);
    sql.update("UPDATE exchange.admins SET enabled=false WHERE id=?", ADMIN);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> balanceRuns.save(ADMIN, requestId, BUYER, "TQUOTE"))
        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  }

  @Test
  void failedBalanceReportInsertLeavesNoSavedResult() {
    grantBalanceRun();
    var requestId = UUID.randomUUID();
    sql.execute(
        "CREATE FUNCTION exchange.reject_balance_report() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN RAISE EXCEPTION 'test storage failure'; END $$");
    sql.execute(
        "CREATE TRIGGER reject_balance_report BEFORE INSERT ON exchange.balance_reconciliation_runs"
            + " FOR EACH ROW EXECUTE FUNCTION exchange.reject_balance_report()");
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> balanceRuns.save(ADMIN, requestId, BUYER, "TQUOTE"))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(balanceReports.request(ADMIN, requestId)).isNull();
    } finally {
      sql.execute("DROP TRIGGER reject_balance_report ON exchange.balance_reconciliation_runs");
      sql.execute("DROP FUNCTION exchange.reject_balance_report()");
    }
    assertThat(balanceRuns.save(ADMIN, requestId, BUYER, "TQUOTE")).isNotNull();
  }

  @Test
  void concurrentBalanceSaveReturnsOneOriginalReport() throws Exception {
    grantBalanceRun();
    var requestId = UUID.randomUUID();
    try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var start = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.Callable<String> task =
          () -> {
            start.await();
            return balanceRuns.save(ADMIN, requestId, BUYER, "TQUOTE").id();
          };
      var first = executor.submit(task);
      var second = executor.submit(task);
      start.countDown();
      assertThat(first.get(10, java.util.concurrent.TimeUnit.SECONDS))
          .isEqualTo(second.get(10, java.util.concurrent.TimeUnit.SECONDS));
    }
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.balance_reconciliation_runs", Long.class))
        .isEqualTo(1);
  }

  @Test
  void balanceHistoryCursorHandlesEqualTimestampsAndValidatesBounds() throws Exception {
    grantBalanceRun();
    var run = balanceRuns.save(ADMIN, UUID.randomUUID(), BUYER, "TQUOTE");
    var at = java.time.Instant.parse("2026-01-01T00:00:00Z");
    sql.update(
        "UPDATE exchange.balance_reconciliation_runs SET recorded_at=?",
        java.sql.Timestamp.from(at));
    sql.update(
        "INSERT INTO exchange.balance_reconciliation_runs SELECT"
            + " gen_random_uuid(),admin_id,gen_random_uuid(),account_id,asset_code,checked_at,recorded_at,entry_count,expected_available,actual_available,expected_reserved,actual_reserved,root_uuid,uuid"
            + " FROM exchange.balance_reconciliation_runs CROSS JOIN generate_series(1,50)");
    var first =
        balanceReports.history(
            new com.titanexchange.reconciliation.BalanceRunSearch(
                BUYER, "TQUOTE", at, at.plusSeconds(1), null, null));
    assertThat(first).hasSize(51);
    var cursor = first.get(49);
    var next =
        balanceReports.history(
            new com.titanexchange.reconciliation.BalanceRunSearch(
                BUYER,
                "TQUOTE",
                at,
                at.plusSeconds(1),
                cursor.recordedAt(),
                UUID.fromString(cursor.id())));
    assertThat(next).hasSize(1);
    assertThat(next.getFirst().id()).isEqualTo(first.get(50).id());
    web.perform(
            get("/admin/reconciliation/balance/runs")
                .with(login())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("from", at.toString())
                .param("to", at.plusSeconds(1).toString()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("다음 50건")));
    web.perform(
            get("/admin/reconciliation/balance/runs")
                .with(login())
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .param("from", at.toString())
                .param("to", at.plusSeconds(32 * 86400).toString()))
        .andExpect(status().isBadRequest());
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                new com.titanexchange.reconciliation.BalanceRunSearch(
                    BUYER, "TQUOTE", at, at.plusSeconds(1), at, null))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                new com.titanexchange.reconciliation.BalanceRunSearch(
                    BUYER, "TQUOTE", at.plusNanos(1), at.plusSeconds(1), null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void balanceReconciliationShowsMissingOpeningAndProtectsItsRoute() throws Exception {
    web.perform(get("/admin/reconciliation/balance").with(login())).andExpect(status().isOk());
    web.perform(
            get("/admin/reconciliation/balance")
                .param("accountId", BUYER.toString())
                .param("asset", "TQUOTE")
                .with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("원장과 잔고에 차이가 있습니다")));
    web.perform(
            get("/admin/reconciliation/balance")
                .param("accountId", BUYER.toString())
                .param("asset", "TBASE")
                .with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("원장 기록이 없습니다")));
    web.perform(
            get("/admin/reconciliation/balance")
                .param("accountId", "bad-id")
                .param("asset", "TQUOTE")
                .with(login()))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/reconciliation/balance").param("accountId", BUYER.toString()).with(login()))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/reconciliation/balance")
                .param("accountId", BUYER.toString())
                .param("asset", "tquote")
                .with(login()))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/reconciliation/balance")
                .param("accountId", uuid(999).toString())
                .param("asset", "TQUOTE")
                .with(login()))
        .andExpect(status().isNotFound());
    web.perform(get("/admin/reconciliation/balance").with(jwt())).andExpect(status().isForbidden());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/reconciliation/balance").with(login()))
        .andExpect(status().isForbidden());
  }

  @Autowired com.titanexchange.reconciliation.TransferBatchService transferBatches;
  @Autowired com.titanexchange.reconciliation.TransferBatchMapper transferBatchMapper;

  @Autowired com.titanexchange.reconciliation.TransferResultNoteMapper transferNotes;

  @Test
  void transferNotesEnforceCsrfPermissionAndEscapeMemo() throws Exception {
    grantBalanceRun();
    var batch =
        transferBatches.start(
            ADMIN,
            UUID.randomUUID(),
            "DEPOSIT",
            java.time.Instant.parse("2026-01-01T00:00:00Z"),
            java.time.Instant.parse("2026-01-02T00:00:00Z"));
    sql.update(
        "DELETE FROM exchange.admin_role_members WHERE admin_id=? AND role_id IN (SELECT id FROM"
            + " exchange.admin_roles WHERE code='OPERATOR')",
        ADMIN);
    UUID transfer = uuid(987);
    transferBatchMapper.save(
        new com.titanexchange.reconciliation.TransferBatchResult(
            batch.id(),
            transfer.toString(),
            java.time.Instant.parse("2026-01-01T00:00:00Z"),
            "ERROR",
            java.time.Instant.now(),
            null,
            "QueryTimeoutException",
            UUID.randomUUID().toString()));
    String path = "/admin/reconciliation/transfer-result", request = UUID.randomUUID().toString();
    web.perform(
            get(path)
                .param("batchId", batch.id())
                .param("transferId", transfer.toString())
                .with(login()))
        .andExpect(status().isOk());
    web.perform(
            post(path + "/notes")
                .param("batchId", batch.id())
                .param("transferId", transfer.toString())
                .param("requestId", request)
                .param("kind", "ACTION_NOTE")
                .param("memo", "<script>alert(1)</script>")
                .with(login()))
        .andExpect(status().isForbidden());
    // 요청을 만든 뒤 VIEWER로 돌아온 상태: 메모 작성 권한을 다시 확인합니다.
    web.perform(
            post(path + "/notes")
                .param("batchId", batch.id())
                .param("transferId", transfer.toString())
                .param("requestId", request)
                .param("kind", "ACTION_NOTE")
                .param("memo", "조사")
                .with(login())
                .with(csrf()))
        .andExpect(status().isForbidden());
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
    var response =
        web.perform(
                post(path + "/notes")
                    .param("batchId", batch.id())
                    .param("transferId", transfer.toString())
                    .param("requestId", request)
                    .param("kind", "ACTION_NOTE")
                    .param("memo", "<script>alert(1)</script>")
                    .param("adminId", uuid(999).toString())
                    .with(login())
                    .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andReturn();
    web.perform(get(response.getResponse().getRedirectedUrl()).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<script>alert(1)</script>"))));
    assertThat(transferNotes.history(batch.id(), transfer.toString(), 0).getFirst().adminId())
        .isEqualTo(ADMIN.toString());
    web.perform(
            post(path + "/notes")
                .param("batchId", batch.id())
                .param("transferId", transfer.toString())
                .param("requestId", request)
                .param("kind", "ACTION_NOTE")
                .param("memo", "다른 내용")
                .with(login())
                .with(csrf()))
        .andExpect(status().isConflict());
    web.perform(
            get(path)
                .param("batchId", batch.id())
                .param("transferId", transfer.toString())
                .param("afterId", "-1")
                .with(login()))
        .andExpect(status().isBadRequest());
    web.perform(
            get(path)
                .param("batchId", batch.id())
                .param("transferId", uuid(999).toString())
                .with(login()))
        .andExpect(status().isNotFound());
    web.perform(
            get(path)
                .param("batchId", batch.id())
                .param("transferId", transfer.toString())
                .with(jwt()))
        .andExpect(status().isForbidden());
  }

  @Test
  void transferBatchRequestChecksCsrfPermissionDuplicatesAndSavedReport() throws Exception {
    String path = "/admin/reconciliation/transfer-batches";
    String from = "2026-01-01T00:00:00Z", to = "2026-01-02T00:00:00Z";
    String request = UUID.randomUUID().toString();
    web.perform(get(path).with(login())).andExpect(status().isOk());
    web.perform(
            post(path)
                .with(login())
                .param("requestId", request)
                .param("kind", "DEPOSIT")
                .param("from", from)
                .param("to", to))
        .andExpect(status().isForbidden());
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("requestId", request)
                .param("kind", "DEPOSIT")
                .param("from", from)
                .param("to", to))
        .andExpect(status().isForbidden());
    grantBalanceRun();
    var response =
        web.perform(
                post(path)
                    .with(login())
                    .with(csrf())
                    .param("requestId", request)
                    .param("kind", "DEPOSIT")
                    .param("from", from)
                    .param("to", to))
            .andExpect(status().is3xxRedirection())
            .andReturn();
    String location = response.getResponse().getRedirectedUrl();
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("requestId", request)
                .param("kind", "DEPOSIT")
                .param("from", from)
                .param("to", to))
        .andExpect(redirectedUrl(location));
    web.perform(
            post(path)
                .with(login())
                .with(csrf())
                .param("requestId", request)
                .param("kind", "WITHDRAWAL")
                .param("from", from)
                .param("to", to))
        .andExpect(status().isConflict());
    web.perform(get(location).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("대기 중")));
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT DO"
            + " NOTHING");
    sql.update(
        "INSERT INTO"
            + " exchange.deposits(id,network_code,asset_code,transaction_hash,event_index,address,memo,amount,confirmations,status,reason_code,root_uuid,parent_uuid,created_at)"
            + " VALUES(?,'SIM','TQUOTE','batch-test',0,'unknown','',20,3,'HELD','UNKNOWN_ADDRESS',?,?,?)",
        uuid(800),
        uuid(801),
        uuid(802),
        java.sql.Timestamp.from(java.time.Instant.parse(from)));
    transferBatches.tick();
    transferBatches.tick();
    web.perform(get(location).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("검사 항목 일치")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("보류·재검토 사유를 조사")));
    web.perform(get(location + "&issuesOnly=true").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("이 페이지에 저장된 결과가 없습니다")));
    web.perform(get(location + "&afterId=" + uuid(999)).with(login()))
        .andExpect(status().isBadRequest());
    web.perform(
            get("/admin/reconciliation/transfer-batch")
                .param("id", uuid(999).toString())
                .with(login()))
        .andExpect(status().isNotFound());
    web.perform(get(path).with(jwt())).andExpect(status().isForbidden());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get(location).with(login())).andExpect(status().isForbidden());
  }

  @Test
  void transferReconciliationRequiresPermissionAndRendersReadOnlyReport() throws Exception {
    String path = "/admin/reconciliation/transfer";
    web.perform(get(path).with(login())).andExpect(status().isOk());
    web.perform(get(path).param("id", "bad").with(login())).andExpect(status().isBadRequest());
    web.perform(get(path).param("id", uuid(999).toString()).with(login()))
        .andExpect(status().isNotFound());
    web.perform(get(path).param("id", uuid(999).toString()).param("kind", "OTHER").with(login()))
        .andExpect(status().isBadRequest());
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT DO"
            + " NOTHING");
    sql.update(
        "INSERT INTO"
            + " exchange.deposits(id,network_code,asset_code,transaction_hash,event_index,address,memo,amount,confirmations,status,reason_code,root_uuid,parent_uuid)"
            + " VALUES(?,'SIM','TQUOTE','test',0,'unknown','',20,3,'HELD','UNKNOWN_ADDRESS',?,?)",
        uuid(800),
        uuid(801),
        uuid(802));
    web.perform(get(path).param("id", uuid(800).toString()).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("검사한 항목이 모두 일치합니다")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("보류·재검토 사유는 별도로 조사")));
    web.perform(get(path).with(jwt())).andExpect(status().isForbidden());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get(path).with(login())).andExpect(status().isForbidden());
  }

  @Test
  void reconciliationShowsReportAndRequiresItsOwnPermission() throws Exception {
    var buy = place(BUYER_ACTOR, "admin-reconciliation", Side.BUY, "100", "1");
    web.perform(get("/admin/reconciliation").with(login())).andExpect(status().isOk());
    web.perform(
            get("/admin/reconciliation").param("orderId", buy.orderId().toString()).with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("검사한 항목이 모두 일치합니다")));
    web.perform(get("/admin/reconciliation").param("orderId", "bad-id").with(login()))
        .andExpect(status().isBadRequest());
    web.perform(get("/admin/reconciliation").param("orderId", uuid(999).toString()).with(login()))
        .andExpect(status().isNotFound());
    web.perform(get("/admin/reconciliation").with(jwt())).andExpect(status().isForbidden());
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/reconciliation").with(login())).andExpect(status().isForbidden());
    balance(BUYER, "TQUOTE", "900", "100");
  }

  @Test
  void loginAndAuthorizationRedirectUseOnlyAdminProvider() throws Exception {
    web.perform(get("/admin"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/admin/login"));
    web.perform(get("/admin/login"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("인증 서버로 이동")));
    web.perform(get("/oauth2/authorization/admin"))
        .andExpect(status().is3xxRedirection())
        .andExpect(
            header()
                .string(
                    "Location", org.hamcrest.Matchers.startsWith("https://login.test/authorize?")));
  }

  @Test
  void enabledAdminSeesMenusAndMarketPage() throws Exception {
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("운영 담당자")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("주문 찾기")));
    web.perform(get("/admin/markets").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("TBASE-TQUOTE")));
    web.perform(get("/admin/markets").param("cursor", "TBASE-TQUOTE").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("조회 결과가 없습니다")));
    web.perform(get("/admin/markets").param("size", "201").with(login()))
        .andExpect(status().isBadRequest());
  }

  @Test
  void revokedRoleAndDisabledIdentityTakeEffectOnNextRequest() throws Exception {
    var first = web.perform(get("/admin").with(login())).andExpect(status().isOk()).andReturn();
    var session = (org.springframework.mock.web.MockHttpSession) first.getRequest().getSession();
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    web.perform(get("/admin/markets").session(session)).andExpect(status().isForbidden());
    web.perform(get("/admin").session(session))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("시장 보기"))));
    sql.update("UPDATE exchange.admins SET enabled=false WHERE id=?", ADMIN);
    web.perform(get("/admin").session(session)).andExpect(status().isForbidden());
    sql.update("UPDATE exchange.admins SET enabled=true WHERE id=?", ADMIN);
    sql.update("UPDATE exchange.principals SET enabled=false WHERE id=?", PRINCIPAL);
    web.perform(get("/admin").session(session)).andExpect(status().isForbidden());
  }

  @Test
  void jwtCustomerUnknownOidcAndUnimplementedRoutesAreRejected() throws Exception {
    web.perform(get("/admin").with(jwt())).andExpect(status().isForbidden());
    web.perform(
            get("/admin")
                .with(
                    oidcLogin()
                        .clientRegistration(clients.findByRegistrationId("admin"))
                        .idToken(token -> token.issuer("https://login.test").subject("unknown"))))
        .andExpect(status().isForbidden());
    web.perform(get("/admin/api/outbox").with(login())).andExpect(status().isForbidden());
    web.perform(post("/admin/orders/anything/cancel").with(login()).with(csrf()))
        .andExpect(status().isForbidden());
    web.perform(get("/v1/balances").with(login())).andExpect(status().isForbidden());
  }

  @Test
  void orderLookupShowsQuantitiesAndBothTraceIdsWithoutMutatingOrder() throws Exception {
    var placed = place(BUYER_ACTOR, "admin-inspect", Side.BUY, "100", "1");
    String html =
        web.perform(
                get("/admin/orders").param("orderId", placed.orderId().toString()).with(login()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    assertThat(html).contains(placed.orderId().toString(), "TBASE-TQUOTE", "생성 요청 UUID");
    assertThat(html)
        .contains(
            sql.queryForObject(
                "SELECT root_uuid::text FROM exchange.commands WHERE id=?",
                String.class,
                placed.commandId()));
    balance(BUYER, "TQUOTE", "900", "100");
    var matched = place(SELLER_ACTOR, "admin-match", Side.SELL, "100", "0.25");
    assertThat(matched.rootUuid()).isNotEqualTo(placed.rootUuid());
    web.perform(get("/admin/orders").param("orderId", placed.orderId().toString()).with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString(placed.rootUuid().toString())))
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString(matched.rootUuid().toString())))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("PARTIALLY_FILLED")));
    assertLedgerAndReservations();
    web.perform(get("/admin/orders").param("orderId", uuid(999).toString()).with(login()))
        .andExpect(status().isNotFound());
    web.perform(get("/admin/orders").param("orderId", "bad-id").with(login()))
        .andExpect(status().isBadRequest());
    web.perform(get("/admin/orders").with(login())).andExpect(status().isOk());
  }

  @Test
  void logoutRequiresCsrfAndEscapesDisplayNames() throws Exception {
    sql.update(
        "UPDATE exchange.admins SET display_name='<script>alert(1)</script>' WHERE id=?", ADMIN);
    web.perform(get("/admin").with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<script>alert"))));
    web.perform(post("/admin/logout").with(login())).andExpect(status().isForbidden());
    web.perform(post("/admin/logout").with(login()).with(csrf()))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/admin/login?logout"));
  }

  @Autowired TradingEngine engine;

  void operatorRole() {
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='OPERATOR'",
        ADMIN);
  }

  AdminCancelOrder adminCancel(UUID orderId, String key, String reason) {
    return new AdminCancelOrder(PRINCIPAL, key, orderId, ADMIN, reason, "127.0.0.1");
  }

  @Test
  void operatorCancelIsAtomicIdempotentAndVisibleInAudit() throws Exception {
    operatorRole();
    var placed = place(BUYER_ACTOR, "admin-order", Side.BUY, "100", "1");
    engine.start();
    try {
      var command = adminCancel(placed.orderId(), "cancel-one", "고객 요청 확인");
      var result = engine.submit(command).await(java.time.Duration.ofSeconds(5));
      assertThat(result.code()).isEqualTo("ORDER_CANCELED");
      assertThat(engine.submit(command).await(java.time.Duration.ofSeconds(5))).isEqualTo(result);
      assertThat(count("admin_audit_logs")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "1000", "0");
      assertThat(
              sql.queryForObject(
                  "SELECT actor_id FROM exchange.commands WHERE id=?",
                  UUID.class,
                  result.commandId()))
          .isEqualTo(PRINCIPAL);
      assertThat(
              sql.queryForObject(
                  "SELECT before_values->>'status' FROM exchange.admin_audit_logs", String.class))
          .isEqualTo("OPEN");
      assertThat(
              sql.queryForObject(
                  "SELECT after_values->>'status' FROM exchange.admin_audit_logs", String.class))
          .isEqualTo("CANCELED");
      web.perform(get("/admin/audit").param("rootUuid", result.rootUuid().toString()).with(login()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("고객 요청 확인")));
      web.perform(get("/admin/cancel-result").param("requestId", "cancel-one").with(login()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("ORDER_CANCELED")));
      assertLedgerAndReservations();
    } finally {
      engine.stop();
    }
  }

  @Test
  void auditWriteFailureRollsBackOrderAndStopsEngine() throws Exception {
    operatorRole();
    var placed = place(BUYER_ACTOR, "admin-order", Side.BUY, "100", "1");
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF"
            + " NEW.outcome='SUCCEEDED' THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN"
            + " NEW; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_audit BEFORE INSERT ON exchange.admin_audit_logs FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_audit()");
    engine.start();
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(adminCancel(placed.orderId(), "fail", "감사 장애 검사"))
                      .await(java.time.Duration.ofSeconds(5)))
          .isInstanceOf(java.util.concurrent.ExecutionException.class);
    } finally {
      engine.stop();
    }
    balance(BUYER, "TQUOTE", "900", "100");
    assertThat(
            sql.queryForObject(
                "SELECT status FROM exchange.orders WHERE id=?", String.class, placed.orderId()))
        .isEqualTo("OPEN");
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.commands WHERE actor_id=?",
                Integer.class,
                PRINCIPAL))
        .isZero();
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.admin_audit_logs", String.class))
        .isEqualTo("UNKNOWN");
    assertLedgerAndReservations();
  }

  @Test
  void executionRechecksPermissionsAndRejectsChangedPayload() throws Exception {
    operatorRole();
    var placed = place(BUYER_ACTOR, "admin-order", Side.BUY, "100", "1");
    engine.start();
    try {
      engine
          .submit(adminCancel(placed.orderId(), "same", "사유 A"))
          .await(java.time.Duration.ofSeconds(5));
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(adminCancel(placed.orderId(), "same", "사유 B"))
                      .await(java.time.Duration.ofSeconds(5)))
          .hasCauseInstanceOf(OrderRequestException.class);
      sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(adminCancel(placed.orderId(), "revoked", "권한 회수"))
                      .await(java.time.Duration.ofSeconds(5)))
          .hasCauseInstanceOf(OrderRequestException.class);
      assertThat(engine.isRunning()).isTrue();
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.admin_audit_logs WHERE outcome='REJECTED'",
                  Integer.class))
          .isEqualTo(2);
    } finally {
      engine.stop();
    }
  }

  @Test
  void formRequiresPermissionCsrfAndReason() throws Exception {
    var placed = place(BUYER_ACTOR, "admin-order", Side.BUY, "100", "1");
    String path = "/admin/orders/" + placed.orderId() + "/cancel";
    web.perform(
            post(path).param("requestId", "one").param("reason", "사유").with(login()).with(csrf()))
        .andExpect(status().isForbidden());
    operatorRole();
    web.perform(post(path).param("requestId", "one").param("reason", "사유").with(login()))
        .andExpect(status().isForbidden());
    web.perform(
            post(path).param("requestId", "one").param("reason", " ").with(login()).with(csrf()))
        .andExpect(status().isBadRequest());
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.admin_audit_logs WHERE"
                    + " error_code='HTTP_ACCESS_DENIED'",
                Integer.class))
        .isEqualTo(2);
    engine.start();
    try {
      web.perform(
              post(path)
                  .param("requestId", "one")
                  .param("reason", "운영 확인")
                  .with(login())
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("ORDER_CANCELED")));
      web.perform(get("/admin/orders").param("orderId", placed.orderId().toString()).with(login()))
          .andExpect(status().isOk())
          .andExpect(
              content()
                  .string(
                      org.hamcrest.Matchers.not(
                          org.hamcrest.Matchers.containsString("사유를 기록하고 잔여 주문 취소"))));
    } finally {
      engine.stop();
    }
  }

  @Test
  void missingOrderAndUnavailableEngineAreAudited() throws Exception {
    operatorRole();
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                engine
                    .submit(adminCancel(uuid(555), "stopped", "엔진 중단"))
                    .await(java.time.Duration.ofSeconds(5)))
        .hasCauseInstanceOf(TradingUnavailableException.class);
    engine.start();
    try {
      var result =
          engine
              .submit(adminCancel(uuid(555), "missing", "없는 주문"))
              .await(java.time.Duration.ofSeconds(5));
      assertThat(result.code()).isEqualTo("ORDER_NOT_FOUND");
      assertThat(count("admin_audit_logs")).isEqualTo(2);
      assertThat(engine.isRunning()).isTrue();
    } finally {
      engine.stop();
    }
  }

  @Test
  void auditSearchRequiresPermissionAndBoundedPeriod() throws Exception {
    web.perform(get("/admin/audit").with(login())).andExpect(status().isForbidden());
    operatorRole();
    web.perform(get("/admin/audit").with(login())).andExpect(status().isOk());
    web.perform(
            get("/admin/audit")
                .param("rootUuid", uuid(555).toString())
                .param("from", "2026-01-01T00:00:00Z")
                .param("to", "2026-03-01T00:00:00Z")
                .with(login()))
        .andExpect(status().isBadRequest());
  }

  @Test
  void partialFillIsPreservedAndRepeatedClosedCancelDoesNotMoveFunds() throws Exception {
    operatorRole();
    var placed = place(BUYER_ACTOR, "partial-buy", Side.BUY, "100", "2");
    place(SELLER_ACTOR, "partial-sell", Side.SELL, "100", "0.5");
    engine.start();
    try {
      var result =
          engine
              .submit(adminCancel(placed.orderId(), "partial-cancel", "잔여만 취소"))
              .await(java.time.Duration.ofSeconds(5));
      assertThat(new java.math.BigDecimal(result.filledQuantity())).isEqualByComparingTo("0.5");
      assertThat(new java.math.BigDecimal(result.canceledQuantity())).isEqualByComparingTo("1.5");
      int entries = count("ledger_entries");
      assertThat(
              engine
                  .submit(adminCancel(placed.orderId(), "closed-cancel", "종료 확인"))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("ORDER_ALREADY_CLOSED");
      assertThat(count("ledger_entries")).isEqualTo(entries);
      balance(BUYER, "TQUOTE", "950", "0");
      assertLedgerAndReservations();
    } finally {
      engine.stop();
    }
  }

  @Test
  void responseTimeoutDoesNotCancelTheQueuedOperation() throws Exception {
    operatorRole();
    var placed = place(BUYER_ACTOR, "pending-buy", Side.BUY, "100", "1");
    engine.start();
    try {
      try (var connection = dataSource.getConnection()) {
        connection.setAutoCommit(false);
        try (var statement = connection.createStatement()) {
          statement
              .executeQuery("SELECT id FROM exchange.engine_state WHERE id=1 FOR UPDATE")
              .close();
          web.perform(
                  post("/admin/orders/" + placed.orderId() + "/cancel")
                      .param("requestId", "pending-cancel")
                      .param("reason", "대기 취소")
                      .with(login())
                      .with(csrf()))
              .andExpect(status().isAccepted())
              .andExpect(content().string(org.hamcrest.Matchers.containsString("처리 중")));
        }
        connection.commit();
      }
      var result =
          engine
              .submit(adminCancel(placed.orderId(), "pending-cancel", "대기 취소"))
              .await(java.time.Duration.ofSeconds(5));
      assertThat(result.code()).isEqualTo("ORDER_CANCELED");
      assertThat(count("admin_audit_logs")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "1000", "0");
    } finally {
      engine.stop();
    }
  }

  @Test
  void auditCursorReadsEqualTimestampsWithoutDuplicates() {
    var mapper = context.getBean(com.titanexchange.admin.AdminAuditMapper.class);
    var time = java.time.Instant.parse("2026-10-12T00:00:00Z");
    var root = uuid(901);
    for (int i = 1; i <= 51; i++)
      mapper.insert(
          new com.titanexchange.admin.AdminAuditRow(
              time,
              uuid(1000 + i),
              ADMIN,
              null,
              uuid(555).toString(),
              "페이지 검사",
              "REJECTED",
              null,
              null,
              "TEST",
              root,
              uuid(2000 + i),
              null,
              "127.0.0.1"));
    var first =
        mapper.findByRoot(
            new com.titanexchange.admin.AdminAuditSearch(
                root, time, time.plusSeconds(1), null, null));
    assertThat(first).hasSize(51);
    var lastDisplayed = first.get(49);
    var second =
        mapper.findByRoot(
            new com.titanexchange.admin.AdminAuditSearch(
                root, time, time.plusSeconds(1), lastDisplayed.occurredAt(), lastDisplayed.id()));
    assertThat(second).hasSize(1);
    assertThat(second.getFirst().id()).isEqualTo(uuid(1051));
    assertThat(
            mapper.findByRoot(
                new com.titanexchange.admin.AdminAuditSearch(
                    root, time.minusSeconds(1), time, null, null)))
        .isEmpty();
  }

  AdminMarketChange marketChange(String key, AdminMarketChange.Action action, String reason) {
    return new AdminMarketChange(PRINCIPAL, key, MARKET, ADMIN, action, reason, "127.0.0.1");
  }

  @Test
  void marketPauseSurvivesRestartAllowsCancelAndResumeUsesExistingBook() throws Exception {
    operatorRole();
    var first = place(BUYER_ACTOR, "first", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "second", Side.BUY, "100", "1");
    engine.start();
    try {
      assertThat(
              engine
                  .submit(marketChange("pause", AdminMarketChange.Action.PAUSE, "점검"))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("MARKET_PAUSED");
      balance(BUYER, "TQUOTE", "800", "200");
      engine.stop();
      engine.start();
      var sell =
          new PlaceOrder(
              SELLER_ACTOR,
              "blocked",
              MARKET,
              Side.SELL,
              new java.math.BigDecimal("100"),
              java.math.BigDecimal.ONE);
      assertThat(engine.submit(sell).await(java.time.Duration.ofSeconds(5)).code())
          .isEqualTo("MARKET_PAUSED");
      assertThat(
              engine
                  .submit(new CancelOrder(BUYER_ACTOR, "cancel", first.orderId()))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("ORDER_CANCELED");
      assertThat(
              engine
                  .submit(marketChange("resume", AdminMarketChange.Action.RESUME, "점검 완료"))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("MARKET_RESUMED");
      var filled =
          engine
              .submit(
                  new PlaceOrder(
                      SELLER_ACTOR,
                      "after-resume",
                      MARKET,
                      Side.SELL,
                      new java.math.BigDecimal("100"),
                      java.math.BigDecimal.ONE))
              .await(java.time.Duration.ofSeconds(5));
      assertThat(filled.status()).isEqualTo("FILLED");
      balance(BUYER, "TQUOTE", "900", "0");
      assertLedgerAndReservations();
    } finally {
      engine.stop();
    }
  }

  @Test
  void replayedPauseDoesNotUndoLaterResumeAndNoOrderNotificationIsCreated() throws Exception {
    operatorRole();
    engine.start();
    try {
      var pause = marketChange("pause", AdminMarketChange.Action.PAUSE, "점검");
      var saved = engine.submit(pause).await(java.time.Duration.ofSeconds(5));
      engine
          .submit(marketChange("resume", AdminMarketChange.Action.RESUME, "완료"))
          .await(java.time.Duration.ofSeconds(5));
      assertThat(engine.submit(pause).await(java.time.Duration.ofSeconds(5))).isEqualTo(saved);
      assertThat(
              sql.queryForObject(
                  "SELECT status FROM exchange.markets WHERE id=?", String.class, MARKET))
          .isEqualTo("OPEN");
      assertThat(count("admin_audit_logs")).isEqualTo(2);
      assertThat(count("outbox")).isZero();
      assertThat(count("ledger_entries")).isZero();
      web.perform(get("/admin/audit").param("rootUuid", saved.rootUuid().toString()).with(login()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("MARKET_PAUSE")));
      web.perform(get("/admin/market-result").param("requestId", "pause").with(login()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("MARKET_PAUSED")));
      web.perform(get("/admin/cancel-result").param("requestId", "pause").with(login()))
          .andExpect(status().isNotFound());
    } finally {
      engine.stop();
    }
  }

  @Test
  void marketAuditFailureRollsBackStatusAndResult() throws Exception {
    operatorRole();
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF"
            + " NEW.outcome='SUCCEEDED' THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN"
            + " NEW; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_audit BEFORE INSERT ON exchange.admin_audit_logs FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_audit()");
    engine.start();
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(marketChange("fail", AdminMarketChange.Action.PAUSE, "점검"))
                      .await(java.time.Duration.ofSeconds(5)))
          .isInstanceOf(java.util.concurrent.ExecutionException.class);
    } finally {
      engine.stop();
    }
    assertThat(
            sql.queryForObject(
                "SELECT status FROM exchange.markets WHERE id=?", String.class, MARKET))
        .isEqualTo("OPEN");
    assertThat(count("commands")).isZero();
    assertThat(count("command_results")).isZero();
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.admin_audit_logs", String.class))
        .isEqualTo("UNKNOWN");
    assertThat(
            sql.queryForObject("SELECT target_type FROM exchange.admin_audit_logs", String.class))
        .isEqualTo("MARKET");
  }

  @Test
  void marketRechecksAuthorityAndRequestContent() throws Exception {
    operatorRole();
    engine.start();
    try {
      var request = marketChange("same", AdminMarketChange.Action.PAUSE, "점검");
      engine.submit(request).await(java.time.Duration.ofSeconds(5));
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(marketChange("same", AdminMarketChange.Action.RESUME, "점검"))
                      .await(java.time.Duration.ofSeconds(5)))
          .hasCauseInstanceOf(OrderRequestException.class);
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(marketChange("same", AdminMarketChange.Action.PAUSE, "다른 사유"))
                      .await(java.time.Duration.ofSeconds(5)))
          .hasCauseInstanceOf(OrderRequestException.class);
      sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  engine
                      .submit(marketChange("revoked", AdminMarketChange.Action.RESUME, "권한 회수"))
                      .await(java.time.Duration.ofSeconds(5)))
          .hasCauseInstanceOf(OrderRequestException.class);
      assertThat(engine.isRunning()).isTrue();
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.admin_audit_logs WHERE outcome='REJECTED'",
                  Integer.class))
          .isEqualTo(3);
    } finally {
      engine.stop();
    }
  }

  @Test
  void missingAndUnreadyMarketsAreRejected() throws Exception {
    operatorRole();
    engine.start();
    try {
      var missing =
          new AdminMarketChange(
              PRINCIPAL,
              "missing",
              uuid(777),
              ADMIN,
              AdminMarketChange.Action.PAUSE,
              "없음",
              "127.0.0.1");
      assertThat(engine.submit(missing).await(java.time.Duration.ofSeconds(5)).code())
          .isEqualTo("MARKET_NOT_FOUND");
      engine
          .submit(marketChange("pause", AdminMarketChange.Action.PAUSE, "점검"))
          .await(java.time.Duration.ofSeconds(5));
      sql.update("UPDATE exchange.assets SET enabled=false WHERE code='TBASE'");
      assertThat(
              engine
                  .submit(marketChange("disabled", AdminMarketChange.Action.RESUME, "재개"))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("MARKET_NOT_READY");
      sql.update("UPDATE exchange.assets SET enabled=true WHERE code='TBASE'");
      sql.update("UPDATE exchange.market_rules SET price_tick=2 WHERE market_id=?", MARKET);
      assertThat(
              engine
                  .submit(marketChange("mismatch", AdminMarketChange.Action.RESUME, "규칙 불일치"))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("MARKET_NOT_READY");
      assertThat(engine.isRunning()).isTrue();
    } finally {
      engine.stop();
    }
  }

  @Test
  void marketFormsRequirePermissionCsrfAndReason() throws Exception {
    String path = "/admin/markets/" + MARKET + "/pause";
    web.perform(get("/admin/market").param("symbol", "TBASE-TQUOTE").with(login()))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("사유를 기록하고 신규 주문 중지"))));
    web.perform(
            post(path)
                .param("requestId", "ui-pause")
                .param("reason", "점검")
                .with(login())
                .with(csrf()))
        .andExpect(status().isForbidden());
    operatorRole();
    web.perform(post(path).param("requestId", "ui-pause").param("reason", "점검").with(login()))
        .andExpect(status().isForbidden());
    web.perform(
            post(path)
                .param("requestId", "ui-pause")
                .param("reason", " ")
                .with(login())
                .with(csrf()))
        .andExpect(status().isBadRequest());
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.admin_audit_logs WHERE action='MARKET_PAUSE' AND"
                    + " error_code='HTTP_ACCESS_DENIED'",
                Integer.class))
        .isEqualTo(2);
    engine.start();
    try {
      web.perform(
              post(path)
                  .param("requestId", "ui-pause")
                  .param("reason", "점검")
                  .with(login())
                  .with(csrf()))
          .andExpect(status().isOk());
      web.perform(get("/admin/market").param("symbol", "TBASE-TQUOTE").with(login()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("사유를 기록하고 신규 주문 재개")));
      web.perform(
              post("/admin/markets/" + MARKET + "/resume")
                  .param("requestId", "ui-resume")
                  .param("reason", "완료")
                  .with(login())
                  .with(csrf()))
          .andExpect(status().isOk());
    } finally {
      engine.stop();
    }
  }

  @Test
  void unavailableMarketOperationIsAuditedAndAlreadyPausedDoesNotMutateAgain() throws Exception {
    operatorRole();
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                engine
                    .submit(marketChange("stopped", AdminMarketChange.Action.PAUSE, "점검"))
                    .await(java.time.Duration.ofSeconds(5)))
        .hasCauseInstanceOf(TradingUnavailableException.class);
    engine.start();
    try {
      engine
          .submit(marketChange("pause", AdminMarketChange.Action.PAUSE, "점검"))
          .await(java.time.Duration.ofSeconds(5));
      assertThat(
              engine
                  .submit(marketChange("already", AdminMarketChange.Action.PAUSE, "상태 확인"))
                  .await(java.time.Duration.ofSeconds(5))
                  .code())
          .isEqualTo("MARKET_ALREADY_PAUSED");
      assertThat(count("admin_audit_logs")).isEqualTo(3);
    } finally {
      engine.stop();
    }
  }

  @Autowired com.titanexchange.admin.AdminOutboxService retryService;
  @Autowired com.titanexchange.admin.AdminOutboxMapper retryMapper;
  @Autowired com.titanexchange.outbox.OutboxStore outboxStore;

  UUID failedNotification() {
    place(BUYER_ACTOR, "notification", Side.BUY, "100", "1");
    var claim = outboxStore.claim();
    assertThat(outboxStore.finish(claim, com.titanexchange.outbox.DeliveryResult.http(400)))
        .isTrue();
    return UUID.fromString(claim.job().id());
  }

  @Test
  void retryAddsOneAttemptPreservesDeliveryIdentityAndNeverRepeatsTrading() {
    operatorRole();
    UUID id = failedNotification();
    var before = retryMapper.find(id);
    int entries = count("ledger_entries");
    int commands = count("commands");
    var result = retryService.retry(ADMIN, id, "retry", "수신 서버 수정", "127.0.0.1");
    assertThat(result.code()).isEqualTo("RETRY_SCHEDULED");
    var queued = retryMapper.find(id);
    assertThat(queued.status()).isEqualTo("RETRY_WAIT");
    assertThat(queued.attemptCount()).isEqualTo(1);
    assertThat(queued.maxAttempts()).isEqualTo(2);
    assertThat(queued.deliveryKey()).isEqualTo(before.deliveryKey());
    assertThat(queued.rootUuid()).isEqualTo(before.rootUuid());
    var claim = outboxStore.claim();
    assertThat(claim.trace().rootUuid()).isEqualTo(before.rootUuid());
    assertThat(claim.trace().uuid()).isNotEqualTo(retryMapper.attempts(id, 0).getFirst().uuid());
    assertThat(outboxStore.finish(claim, com.titanexchange.outbox.DeliveryResult.http(503)))
        .isTrue();
    assertThat(retryMapper.find(id).status()).isEqualTo("FAILED");
    assertThat(retryService.retry(ADMIN, id, "retry", "수신 서버 수정", "127.0.0.1")).isEqualTo(result);
    assertThat(outboxStore.claim()).isNull();
    assertThat(count("admin_audit_logs")).isEqualTo(1);
    retryService.retry(ADMIN, id, "retry-again", "다시 확인", "127.0.0.1");
    var next = outboxStore.claim();
    assertThat(outboxStore.finish(claim, com.titanexchange.outbox.DeliveryResult.http(200)))
        .isFalse();
    assertThat(outboxStore.finish(next, com.titanexchange.outbox.DeliveryResult.http(200)))
        .isTrue();
    assertThat(retryService.retry(ADMIN, id, "success", "확인", "127.0.0.1").code())
        .isEqualTo("OUTBOX_NOT_FAILED");
    assertThat(count("commands")).isEqualTo(commands);
    assertThat(count("ledger_entries")).isEqualTo(entries);
    balance(BUYER, "TQUOTE", "900", "100");
    assertLedgerAndReservations();
  }

  @Test
  void retryFormsEnforcePermissionCsrfAndRenderSearchDetailAndResult() throws Exception {
    UUID id = failedNotification();
    String path = "/admin/outbox/" + id + "/retry";
    web.perform(get("/admin/outbox").with(login())).andExpect(status().isOk());
    web.perform(get("/admin/outbox/detail").param("id", id.toString()).with(login()))
        .andExpect(status().isOk());
    web.perform(
            post(path).param("requestId", "ui").param("reason", "확인").with(login()).with(csrf()))
        .andExpect(status().isForbidden());
    operatorRole();
    web.perform(post(path).param("requestId", "ui").param("reason", "확인").with(login()))
        .andExpect(status().isForbidden());
    web.perform(post(path).param("requestId", "ui").param("reason", " ").with(login()).with(csrf()))
        .andExpect(status().isBadRequest());
    web.perform(
            post(path).param("requestId", "ui").param("reason", "확인").with(login()).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("RETRY_SCHEDULED")));
    web.perform(get("/admin/outbox/result").param("requestId", "ui").with(login()))
        .andExpect(status().isOk());
    web.perform(
            get("/admin/outbox")
                .param("from", "2026-01-01T00:00:00Z")
                .param("to", "2026-03-01T00:00:00Z")
                .with(login()))
        .andExpect(status().isBadRequest());
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.admin_audit_logs WHERE action='OUTBOX_RETRY' AND"
                    + " error_code='HTTP_ACCESS_DENIED'",
                Integer.class))
        .isEqualTo(2);
  }

  @Test
  void retryConflictsRevocationAndMissingJobsDoNotScheduleWork() {
    operatorRole();
    UUID id = failedNotification();
    retryService.retry(ADMIN, id, "same", "확인", "127.0.0.1");
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> retryService.retry(ADMIN, id, "same", "다른 사유", "127.0.0.1"))
        .isInstanceOf(com.titanexchange.admin.AdminOutboxService.Conflict.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> retryService.retry(ADMIN, uuid(999), "same", "확인", "127.0.0.1"))
        .isInstanceOf(com.titanexchange.admin.AdminOutboxService.Conflict.class);
    assertThat(retryService.retry(ADMIN, uuid(999), "missing", "확인", "127.0.0.1").code())
        .isEqualTo("OUTBOX_NOT_FOUND");
    assertThat(retryMapper.result(uuid(999), "same")).isNull();
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> retryService.retry(ADMIN, id, "same", "확인", "127.0.0.1"))
        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  }

  @Test
  void retryAuditFailureRollsBackReservationAndIdempotencyResult() {
    operatorRole();
    UUID id = failedNotification();
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF"
            + " NEW.outcome='SUCCEEDED' THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN"
            + " NEW; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_audit BEFORE INSERT ON exchange.admin_audit_logs FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_audit()");
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> retryService.retry(ADMIN, id, "rollback", "확인", "127.0.0.1"))
        .isInstanceOf(RuntimeException.class);
    assertThat(retryMapper.find(id).status()).isEqualTo("FAILED");
    assertThat(retryMapper.result(ADMIN, "rollback")).isNull();
    assertThat(sql.queryForObject("SELECT outcome FROM exchange.admin_audit_logs", String.class))
        .isEqualTo("UNKNOWN");
  }

  @Test
  void concurrentRetryRequestsReserveOnlyOneExtraAttempt() throws Exception {
    operatorRole();
    UUID id = failedNotification();
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var first = pool.submit(() -> retryService.retry(ADMIN, id, "same", "확인", "127.0.0.1"));
      var second = pool.submit(() -> retryService.retry(ADMIN, id, "same", "확인", "127.0.0.1"));
      assertThat(first.get()).isEqualTo(second.get());
    }
    assertThat(count("admin_audit_logs")).isEqualTo(1);
    assertThat(retryService.retry(ADMIN, id, "another", "확인", "127.0.0.1").code())
        .isEqualTo("OUTBOX_NOT_FAILED");
    var claim = outboxStore.claim();
    assertThat(retryService.retry(ADMIN, id, "processing", "확인", "127.0.0.1").code())
        .isEqualTo("OUTBOX_NOT_FAILED");
    assertThat(outboxStore.finish(claim, com.titanexchange.outbox.DeliveryResult.http(200)))
        .isTrue();
  }

  @Test
  void failedNotificationCursorHandlesEqualTimesAndAttemptOverflow() {
    operatorRole();
    UUID id = failedNotification();
    var time = java.time.Instant.parse("2026-10-12T00:00:00Z");
    sql.update(
        "UPDATE exchange.outbox SET created_at=?,attempt_count=2147483647,max_attempts=2147483647"
            + " WHERE id=?",
        java.sql.Timestamp.from(time),
        id);
    assertThat(retryService.retry(ADMIN, id, "limit", "확인", "127.0.0.1").code())
        .isEqualTo("ATTEMPT_LIMIT_REACHED");
    var search =
        new com.titanexchange.admin.AdminOutboxSearch(time, time.plusSeconds(1), null, null);
    assertThat(retryMapper.failed(search)).hasSize(1);
    assertThat(
            retryMapper.failed(
                new com.titanexchange.admin.AdminOutboxSearch(time, time.plusSeconds(1), time, id)))
        .isEmpty();
    assertThat(
            retryMapper.failed(
                new com.titanexchange.admin.AdminOutboxSearch(
                    time.minusSeconds(1), time, null, null)))
        .isEmpty();
    assertThat(retryMapper.attempts(id, 1)).isEmpty();
  }

  @Test
  void failedNotificationPagesDoNotSkipRowsWithEqualCreationTimes() throws Exception {
    var time = java.time.Instant.parse("2026-10-12T00:00:00Z");
    for (int i = 0; i < 51; i++) place(BUYER_ACTOR, "page-" + i, Side.BUY, "100", "0.01");
    sql.update(
        "UPDATE exchange.outbox SET status='FAILED',completed_at=CURRENT_TIMESTAMP,created_at=?",
        java.sql.Timestamp.from(time));
    var first =
        retryMapper.failed(
            new com.titanexchange.admin.AdminOutboxSearch(time, time.plusSeconds(1), null, null));
    assertThat(first).hasSize(51);
    var last = first.get(49);
    var next =
        retryMapper.failed(
            new com.titanexchange.admin.AdminOutboxSearch(
                time, time.plusSeconds(1), last.createdAt(), UUID.fromString(last.id())));
    assertThat(next).hasSize(1);
    assertThat(next.getFirst()).isEqualTo(first.getLast());
    web.perform(
            get("/admin/outbox")
                .param("from", time.toString())
                .param("to", time.plusSeconds(1).toString())
                .with(login()))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("다음 50건")));
  }

  @Test
  void withdrawalPagesEscapeMemoAndRequirePermissionAndCsrf() throws Exception {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    engine.start();
    try {
      var result =
          engine
              .submit(
                  new RequestWithdrawal(
                      BUYER_ACTOR,
                      "withdrawal-ui",
                      "TQUOTE",
                      "sim-recipient",
                      "<script>alert(1)</script>",
                      new java.math.BigDecimal("10")))
              .await(java.time.Duration.ofSeconds(5));
      String id = result.withdrawalId().toString();
      web.perform(get("/admin/withdrawals").with(login()))
          .andExpect(status().isOk())
          .andExpect(view().name("admin/withdrawals"));
      var viewer =
          web.perform(get("/admin/withdrawals/" + id).with(login()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(viewer)
          .contains("&lt;script&gt;")
          .doesNotContain("<script>alert(1)</script>", "id=\"approveReason\"");
      web.perform(
              post("/admin/withdrawals/" + id + "/approve")
                  .with(login())
                  .with(csrf())
                  .param("requestId", "denied")
                  .param("reason", "check"))
          .andExpect(status().isForbidden());
      sql.update(
          "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
              + " code='OPERATOR'",
          ADMIN);
      var operator =
          web.perform(get("/admin/withdrawals/" + id).with(login()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(operator).contains("_csrf", "approveReason", "rejectReason");
      web.perform(
              post("/admin/withdrawals/" + id + "/approve")
                  .with(login())
                  .param("requestId", "csrf-denied")
                  .param("reason", "check"))
          .andExpect(status().isForbidden());
      var response =
          web.perform(
                  post("/admin/withdrawals/" + id + "/approve")
                      .with(login())
                      .with(csrf())
                      .param("requestId", "approve-ui")
                      .param("reason", "확인"))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).isIn(200, 202);
      for (int i = 0; i < 100; i++) {
        response =
            web.perform(
                    get("/admin/withdrawals/result").with(login()).param("requestId", "approve-ui"))
                .andReturn()
                .getResponse();
        if (response.getStatus() == 200) break;
        Thread.sleep(20);
      }
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentAsString()).contains("APPROVED");
      balance(BUYER, "TQUOTE", "989", "11");
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.admin_audit_logs WHERE action='WITHDRAWAL_APPROVE'"
                      + " AND outcome='REJECTED'",
                  Integer.class))
          .isEqualTo(2);
    } finally {
      engine.stop();
    }
  }

  @Autowired com.titanexchange.admin.AdminWithdrawalHistory withdrawalHistory;

  UUID historyWithdrawal(String key) throws Exception {
    return engine
        .submit(
            new RequestWithdrawal(
                BUYER_ACTOR, key, "TQUOTE", "sim-recipient", "", new java.math.BigDecimal("10")))
        .await(java.time.Duration.ofSeconds(5))
        .withdrawalId();
  }

  void historyRules() {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
  }

  @Test
  void withdrawalAttemptHistoryPagesByNumberAndStaysWithinWithdrawal() throws Exception {
    historyRules();
    engine.start();
    try {
      UUID id = historyWithdrawal("history"), other = historyWithdrawal("other-history");
      sql.update(
          "INSERT INTO"
              + " exchange.withdrawal_attempts(id,withdrawal_id,attempt_number,operation,root_uuid,parent_uuid,started_at,completed_at,outcome)"
              + " SELECT"
              + " gen_random_uuid(),id,n,'LOOKUP',root_uuid,parent_uuid,'2026-01-01T00:00:00Z'::timestamptz,'2026-01-01T00:00:00Z'::timestamptz,'NOT_FOUND'"
              + " FROM exchange.withdrawals CROSS JOIN generate_series(1,53) n WHERE id=?",
          id);
      sql.update(
          "INSERT INTO"
              + " exchange.withdrawal_attempts(id,withdrawal_id,attempt_number,operation,root_uuid,parent_uuid,outcome,error_code,completed_at)"
              + " SELECT"
              + " gen_random_uuid(),id,1,'SEND',root_uuid,parent_uuid,'UNKNOWN','OTHER_WITHDRAWAL_ONLY',clock_timestamp()"
              + " FROM exchange.withdrawals WHERE id=?",
          other);
      var first = withdrawalHistory.page(id, null);
      assertThat(first.items()).hasSize(50);
      assertThat(first.items())
          .extracting(a -> a.number())
          .containsExactlyElementsOf(
              java.util.stream.IntStream.iterate(53, n -> n - 1).limit(50).boxed().toList());
      assertThat(first.nextBefore()).isEqualTo(4);
      var second = withdrawalHistory.page(id, first.nextBefore());
      assertThat(second.items()).extracting(a -> a.number()).containsExactly(3, 2, 1);
      assertThat(second.nextBefore()).isNull();
      web.perform(get("/admin/withdrawals/" + id).with(login()))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("before=4")))
          .andExpect(
              content()
                  .string(
                      org.hamcrest.Matchers.not(
                          org.hamcrest.Matchers.containsString("OTHER_WITHDRAWAL_ONLY"))));
      web.perform(get("/admin/withdrawals/" + id).with(login()).param("before", "4"))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("최신 시도로 돌아가기")))
          .andExpect(
              content()
                  .string(
                      org.hamcrest.Matchers.not(
                          org.hamcrest.Matchers.containsString("이전 시도 50건"))));
      for (String bad : java.util.List.of("0", "-1", "bad", "2147483648"))
        web.perform(get("/admin/withdrawals/" + id).with(login()).param("before", bad))
            .andExpect(status().isBadRequest());
      web.perform(get("/admin/withdrawals/" + id).with(login()).param("before", "1"))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("전송·조회 시도 이력이 없습니다.")));
      web.perform(get("/admin/withdrawals/" + UUID.randomUUID()).with(login()))
          .andExpect(status().isNotFound());
      assertThat(count("commands")).isEqualTo(2);
      balance(BUYER, "TQUOTE", "978", "22");
    } finally {
      engine.stop();
    }
  }

  @Test
  void withdrawalUnknownHistoryShowsExpiredLeaseEscapesFieldsAndRequiresReadPermission()
      throws Exception {
    historyRules();
    engine.start();
    try {
      UUID id = historyWithdrawal("unknown-history"), attempt = UUID.randomUUID();
      sql.update(
          "UPDATE exchange.withdrawals SET"
              + " status='UNKNOWN',attempt_count=1,lease_owner=?,lease_until=clock_timestamp()-interval"
              + " '1 second',provider_transaction_id='<script>wallet()</script>' WHERE id=?",
          attempt,
          id);
      sql.update(
          "INSERT INTO"
              + " exchange.withdrawal_attempts(id,withdrawal_id,attempt_number,operation,root_uuid,parent_uuid,outcome,error_code,http_status)"
              + " SELECT"
              + " ?,id,1,'SEND',root_uuid,parent_uuid,'RUNNING','<script>error()</script>',503 FROM"
              + " exchange.withdrawals WHERE id=?",
          attempt,
          id);
      String root =
          sql.queryForObject(
              "SELECT root_uuid::text FROM exchange.withdrawals WHERE id=?", String.class, id);
      String page =
          web.perform(get("/admin/withdrawals/" + id).with(login()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(page)
          .contains(
              "전송 결과를 아직 확인하지 못했습니다",
              "작업 소유권이 만료되었습니다",
              root,
              attempt.toString(),
              "&lt;script&gt;wallet()",
              "&lt;script&gt;error()",
              "503");
      assertThat(page)
          .doesNotContain(
              "<script>wallet()", "<script>error()", "id=\"approveReason\"", "id=\"rejectReason\"");
      web.perform(get("/admin/withdrawals/" + id)).andExpect(status().is3xxRedirection());
      sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
      web.perform(get("/admin/withdrawals/" + id).with(login())).andExpect(status().isForbidden());
      assertThat(count("commands")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "989", "11");
    } finally {
      engine.stop();
    }
  }

  @Test
  void withdrawalAttentionUsesReadPermissionAndDoesNotChangeMoney() throws Exception {
    historyRules();
    engine.start();
    try {
      UUID id = historyWithdrawal("attention");
      // 승인 대기 신청은 전송 처리 정체에 포함하지 않습니다.
      sql.update(
          "UPDATE exchange.withdrawals SET updated_at=clock_timestamp()-interval '1 day' WHERE"
              + " id=?",
          id);
      web.perform(get("/admin/withdrawals/attention").with(login()))
          .andExpect(status().isOk())
          .andExpect(
              content().string(org.hamcrest.Matchers.containsString("현재 기준에 해당하는 출금이 없습니다.")));
      sql.update("UPDATE exchange.withdrawals SET status='APPROVED' WHERE id=?", id);
      String body =
          web.perform(get("/admin/withdrawals/attention").with(login()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(body).contains(id.toString(), "승인·전송 후 장시간 미종결", "외부 경보가 꺼져 있습니다");
      web.perform(get("/admin/withdrawals/attention")).andExpect(status().is3xxRedirection());
      sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
      web.perform(get("/admin/withdrawals/attention").with(login()))
          .andExpect(status().isForbidden());
      assertThat(count("commands")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "989", "11");
    } finally {
      engine.stop();
    }
  }

  @Test
  void adminDepositReadShowsUnassignedHeldAndEscapesProviderFields() throws Exception {
    historyRules();
    engine.start();
    try {
      UUID system = uuid(90);
      sql.update(
          "INSERT INTO exchange.principals(id,kind,issuer,subject)"
              + " VALUES(?,'SYSTEM','test','deposit-admin')",
          system);
      var deposit =
          engine
              .submit(
                  new ObserveDeposit(
                      system,
                      "admin-deposit",
                      "TQUOTE",
                      "<script>tx()</script>",
                      0,
                      "sim-unknown",
                      "",
                      new java.math.BigDecimal("10"),
                      1,
                      true))
              .await(java.time.Duration.ofSeconds(5));
      String path = "/admin/deposits/" + deposit.depositId();
      String body =
          web.perform(get(path).with(login()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(body)
          .contains("HELD", "연결되지 않음", "&lt;script&gt;tx()")
          .doesNotContain("<script>tx()</script>");
      web.perform(get("/admin/deposits").with(login())).andExpect(status().isOk());
      web.perform(get(path)).andExpect(status().is3xxRedirection());
      sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
      web.perform(get(path).with(login())).andExpect(status().isForbidden());
      balance(BUYER, "TQUOTE", "1000", "0");
    } finally {
      engine.stop();
    }
  }
}
