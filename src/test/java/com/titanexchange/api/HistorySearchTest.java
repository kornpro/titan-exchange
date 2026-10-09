package com.titanexchange.api;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HistorySearchTest {
  final UUID actor = UUID.randomUUID();
  final Instant from = Instant.parse("2026-10-01T00:00:00Z");
  final Instant to = Instant.parse("2026-11-01T00:00:00Z");

  @Test
  void cursorPreservesMicrosecondsAndId() {
    var first = HistorySearch.create(actor, "orders", from, to, null, null, null, 2, null);
    Instant time = from.plusNanos(123456000);
    UUID id = UUID.randomUUID();
    String cursor = HistoryCursor.encode(first.searchKey(), time, id.toString());
    var next = HistorySearch.create(actor, "orders", from, to, null, null, null, 100, cursor);
    assertThat(next.after()).isEqualTo(new HistoryCursor.Position(time, id));
    assertThat(next.limit()).isEqualTo(101);
  }

  @Test
  void cursorCannotBeReusedForDifferentFiltersCustomerOrResource() {
    var first = HistorySearch.create(actor, "orders", from, to, null, null, null, 2, null);
    String cursor =
        HistoryCursor.encode(first.searchKey(), from.plusSeconds(1), UUID.randomUUID().toString());
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "orders", from, to, null, Side.BUY, null, 2, cursor))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                HistorySearch.create(
                    UUID.randomUUID(), "orders", from, to, null, null, null, 2, cursor))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "trades", from, to, null, null, null, 2, cursor))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                HistorySearch.create(
                    actor, "orders", from.plusSeconds(1), to, null, null, null, 2, cursor))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void invalidRangeSizeAndCursorAreRejected() {
    assertThatThrownBy(
            () ->
                HistorySearch.create(
                    actor, "orders", from, to.plusSeconds(1), null, null, null, 2, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "orders", to, from, null, null, null, 2, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                HistorySearch.create(
                    actor, "orders", from.plusNanos(1), to, null, null, null, 2, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "orders", from, to, null, null, null, 201, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "orders", from, to, null, null, null, 2, "bad!"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "orders", from, to, "bad", null, null, 2, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void outOfRangeCursorIsRejected() {
    var first = HistorySearch.create(actor, "orders", from, to, null, null, null, 2, null);
    String cursor = HistoryCursor.encode(first.searchKey(), to, UUID.randomUUID().toString());
    assertThatThrownBy(
            () -> HistorySearch.create(actor, "orders", from, to, null, null, null, 2, cursor))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
