package com.titanexchange.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/** 커서는 마지막 행의 위치입니다. 고객 권한은 매번 SQL에서 별도로 검사합니다. */
public final class HistoryCursor {
  public record Position(Instant time, UUID id) {}

  static String searchKey(
      UUID actor,
      String resource,
      Instant from,
      Instant to,
      String market,
      String side,
      String status) {
    String value =
        actor + "|" + resource + "|" + from + "|" + to + "|" + market + "|" + side + "|" + status;
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }

  static String encode(String searchKey, Instant time, String id) {
    String value = "1|" + searchKey + "|" + time + "|" + id;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  static Position decode(String cursor, String searchKey, Instant from, Instant to) {
    if (cursor == null) return null;
    try {
      if (cursor.isBlank() || cursor.length() > 512) throw new IllegalArgumentException();
      String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      String[] parts = value.split("\\|", -1);
      if (parts.length != 4 || !parts[0].equals("1") || !parts[1].equals(searchKey))
        throw new IllegalArgumentException();
      Instant time = Instant.parse(parts[2]);
      UUID id = UUID.fromString(parts[3]);
      if (!id.toString().equals(parts[3])
          || time.isBefore(from)
          || !time.isBefore(to)
          || time.getNano() % 1000 != 0) throw new IllegalArgumentException();
      return new Position(time, id);
    } catch (RuntimeException error) {
      throw new IllegalArgumentException("커서가 잘못되었거나 검색 조건이 변경되었습니다. 첫 페이지부터 조회하세요.");
    }
  }
}
