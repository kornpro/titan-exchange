package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.ha.SharedReservationLab;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SharedReservationDatabaseTest extends TradingDatabaseSupport {
  private SharedReservationLab lab;

  @BeforeEach
  void prepareLab() {
    sql.execute("CREATE SCHEMA IF NOT EXISTS ha_lab");
    sql.execute(
        "CREATE TABLE IF NOT EXISTS ha_lab.market(name text PRIMARY KEY, epoch bigint NOT NULL)");
    sql.execute(
        "CREATE TABLE IF NOT EXISTS ha_lab.account(id int PRIMARY KEY, available bigint"
            + " CHECK(available>=0), reserved bigint CHECK(reserved>=0), spent bigint"
            + " CHECK(spent>=0))");
    sql.execute(
        "CREATE TABLE IF NOT EXISTS ha_lab.reservation(request text PRIMARY KEY, market text NOT"
            + " NULL, amount bigint NOT NULL, remaining bigint CHECK(remaining>=0))");
    sql.execute(
        "CREATE TABLE IF NOT EXISTS ha_lab.fill(id text PRIMARY KEY, request text NOT NULL, amount"
            + " bigint CHECK(amount>0 AND amount<>999))");
    sql.execute("TRUNCATE ha_lab.fill,ha_lab.reservation,ha_lab.account,ha_lab.market");
    sql.execute("INSERT INTO ha_lab.market VALUES ('A',1),('B',1)");
    sql.execute("INSERT INTO ha_lab.account VALUES (1,100,0,0)");
    lab = new SharedReservationLab(dataSource);
  }

  @Test
  void twoMarketsCannotReserveTheSameMoney() throws Exception {
    var start = new CountDownLatch(1);
    try (var workers = Executors.newFixedThreadPool(2)) {
      var first = workers.submit(() -> reserveAfter(start, "a", "A"));
      var second = workers.submit(() -> reserveAfter(start, "b", "B"));
      start.countDown();
      assertThat(first.get(10, TimeUnit.SECONDS) ^ second.get(10, TimeUnit.SECONDS)).isTrue();
    }
    assertThat(sql.queryForObject("SELECT available FROM ha_lab.account", Long.class))
        .isEqualTo(20);
    assertThat(sql.queryForObject("SELECT reserved FROM ha_lab.account", Long.class)).isEqualTo(80);
    reconcile();
  }

  private boolean reserveAfter(CountDownLatch start, String request, String market)
      throws Exception {
    start.await();
    try {
      lab.reserve(request, market, 1, 80);
      return true;
    } catch (IllegalStateException error) {
      assertThat(error).hasMessage("INSUFFICIENT_FUNDS");
      return false;
    }
  }

  @Test
  void retryAndHandoverKeepReservationAndFenceOldMarket() throws Exception {
    var first = lab.reserve("a", "A", 1, 80);
    assertThat(lab.reserve("a", "A", 1, 80)).isEqualTo(first);
    assertThatThrownBy(() -> lab.reserve("a", "B", 1, 80)).hasMessage("REQUEST_CONTENT_CHANGED");
    lab.spend("a", "A", 1, "fill-1", 30);
    long epoch = lab.transfer("A");
    assertThatThrownBy(() -> lab.cancel("a", "A", 1)).hasMessage("STALE_MARKET_OWNER");
    // 새 객체(재시작)도 메모리가 아닌 DB 예약과 체결 번호를 읽습니다.
    var restarted = new SharedReservationLab(dataSource);
    restarted.spend("a", "A", epoch, "fill-1", 30);
    restarted.cancel("a", "A", epoch);
    restarted.cancel("a", "A", epoch);
    assertThat(sql.queryForObject("SELECT available FROM ha_lab.account", Long.class))
        .isEqualTo(70);
    assertThat(sql.queryForObject("SELECT spent FROM ha_lab.account", Long.class)).isEqualTo(30);
    assertThatThrownBy(() -> restarted.spend("a", "A", epoch, "late-fill", 1))
        .hasMessage("RESERVATION_EXCEEDED");
    reconcile();
  }

  @Test
  void fillAndCancelRaceNeverSpendReleasedFunds() throws Exception {
    lab.reserve("a", "A", 1, 80);
    var start = new CountDownLatch(1);
    try (var workers = Executors.newFixedThreadPool(2)) {
      var fill =
          workers.submit(
              () -> {
                start.await();
                try {
                  lab.spend("a", "A", 1, "fill", 30);
                } catch (IllegalStateException error) {
                  assertThat(error).hasMessage("RESERVATION_EXCEEDED");
                }
                return null;
              });
      var cancel =
          workers.submit(
              () -> {
                start.await();
                lab.cancel("a", "A", 1);
                return null;
              });
      start.countDown();
      fill.get(10, TimeUnit.SECONDS);
      cancel.get(10, TimeUnit.SECONDS);
    }
    assertThat(sql.queryForObject("SELECT reserved FROM ha_lab.account", Long.class)).isZero();
    reconcile();
  }

  @Test
  void journalFailureRollsBackReservationConsumption() throws Exception {
    sql.update("UPDATE ha_lab.account SET available=1000");
    lab.reserve("a", "A", 1, 1000);
    assertThatThrownBy(() -> lab.spend("a", "A", 1, "bad", 999))
        .isInstanceOf(java.sql.SQLException.class);
    assertThat(sql.queryForObject("SELECT reserved FROM ha_lab.account", Long.class))
        .isEqualTo(1000);
    assertThat(sql.queryForObject("SELECT spent FROM ha_lab.account", Long.class)).isZero();
    assertThat(sql.queryForObject("SELECT remaining FROM ha_lab.reservation", Long.class))
        .isEqualTo(1000);
    assertThat(sql.queryForObject("SELECT count(*) FROM ha_lab.fill", Integer.class)).isZero();
  }

  private void reconcile() {
    assertThat(
            sql.queryForObject("SELECT available+reserved+spent FROM ha_lab.account", Long.class))
        .isEqualTo(100);
    assertThat(
            sql.queryForObject(
                "SELECT reserved-(SELECT coalesce(sum(remaining),0) FROM ha_lab.reservation) FROM"
                    + " ha_lab.account",
                Long.class))
        .isZero();
    assertThat(
            sql.queryForObject(
                "SELECT spent-(SELECT coalesce(sum(amount),0) FROM ha_lab.fill) FROM"
                    + " ha_lab.account",
                Long.class))
        .isZero();
  }
}
