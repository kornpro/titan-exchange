package com.titanexchange.replay;

import com.titanexchange.common.JsonSupport;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.ibatis.annotations.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 한 번에 거대한 JSON을 DB에서 만들지 않고, 마지막 키 다음의 500행씩 읽습니다. */
@Component
public class FinancialStateReader {
  public static final int MAX_ROWS = 100_000;
  public static final int MAX_BYTES = 64_000_000;
  private final Pages pages;
  private final JsonMapper json = JsonSupport.mapper();

  public FinancialStateReader(Pages pages) {
    this.pages = pages;
  }

  @Mapper
  public interface Pages {
    record Row(String key, String secondKey, String body) {}

    @Select(
        """
        SELECT account_id::text AS key, asset_code AS second_key,
          jsonb_build_object('account_id',account_id,'account_kind',account_kind,
          'asset_code',asset_code,'available',available,'reserved',reserved)::text AS body
        FROM exchange.balances
        WHERE (CAST(#{key} AS uuid) IS NULL OR (account_id,asset_code) > (CAST(#{key} AS uuid),#{second}))
        ORDER BY account_id,asset_code LIMIT 500
        """)
    List<Row> balances(@Param("key") String key, @Param("second") String second);

    @Select(
        """
        SELECT id::text AS key, '' AS second_key, to_jsonb(o)::text AS body
        FROM exchange.orders o WHERE (CAST(#{key} AS uuid) IS NULL OR id > CAST(#{key} AS uuid)) ORDER BY id LIMIT 500
        """)
    List<Row> orders(@Param("key") String key);

    @Select(
        """
        SELECT id::text AS key, '' AS second_key, to_jsonb(w)::text AS body
        FROM exchange.withdrawals w WHERE (CAST(#{key} AS uuid) IS NULL OR id > CAST(#{key} AS uuid)) ORDER BY id LIMIT 500
        """)
    List<Row> withdrawals(@Param("key") String key);

    @Select(
        """
        SELECT id::text AS key,NULL::text AS second_key,to_jsonb(s)::text AS body FROM exchange.partner_settlements s
        WHERE (CAST(#{key} AS uuid) IS NULL OR id>CAST(#{key} AS uuid)) ORDER BY id LIMIT 500
        """)
    List<Row> settlements(@Param("key") String key);

    @Select(
        "SELECT id::text AS key,NULL::text AS second_key,to_jsonb(r)::text AS body FROM"
            + " exchange.ramps r WHERE (CAST(#{key} AS uuid) IS NULL OR id>CAST(#{key} AS uuid))"
            + " ORDER BY id LIMIT 500")
    List<Row> ramps(@Param("key") String key);

    @Select(
        """
        SELECT c.command_sequence::text AS key, '' AS second_key,
          jsonb_build_object('command',to_jsonb(c),'response',r.response_body)::text AS body
        FROM exchange.commands c LEFT JOIN exchange.command_results r ON r.command_id=c.id
        WHERE c.command_sequence > #{sequence} ORDER BY c.command_sequence LIMIT 500
        """)
    List<Row> responses(@Param("sequence") long sequence);
  }

  public String current() {
    var root = json.createObjectNode();
    long bytes = 0;
    for (String name :
        List.of("balances", "orders", "withdrawals", "settlements", "ramps", "responses")) {
      var rows = root.putArray(name);
      // UUID 0도 누락하지 않도록 첫 조회에는 커서를 지정하지 않습니다.
      String key = null, second = "";
      while (true) {
        List<Pages.Row> batch =
            switch (name) {
              case "balances" -> pages.balances(key, second);
              case "orders" -> pages.orders(key);
              case "withdrawals" -> pages.withdrawals(key);
              case "settlements" -> pages.settlements(key);
              case "ramps" -> pages.ramps(key);
              default -> pages.responses(key == null ? 0 : Long.parseLong(key));
            };
        if (batch.isEmpty()) break;
        for (var row : batch) {
          bytes += row.body().getBytes(StandardCharsets.UTF_8).length;
          if (rows.size() >= MAX_ROWS || bytes > MAX_BYTES)
            throw new IllegalStateException("FINANCIAL_REPLAY_LIMIT");
          rows.add(json.readTree(row.body()));
        }
        var last = batch.getLast();
        key = last.key();
        second = last.secondKey();
      }
    }
    String body = root.toString();
    if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
      throw new IllegalStateException("FINANCIAL_REPLAY_LIMIT");
    return body;
  }
}
