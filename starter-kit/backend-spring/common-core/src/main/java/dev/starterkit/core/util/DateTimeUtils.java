package dev.starterkit.core.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Purpose: Convert ISO instants and calculate date boundaries in an explicit time zone.
 * Dependencies: JDK java.time.
 * Example: DateTimeUtils.startOfDay(date, ZoneId.of("Asia/Seoul")).
 */
public final class DateTimeUtils {
    private DateTimeUtils() {}

    public static Instant parseInstant(String value) {
        return Instant.parse(value);
    }

    public static Instant startOfDay(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone).toInstant();
    }

    public static String format(Instant instant, ZoneId zone, String pattern, Locale locale) {
        return DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).format(instant);
    }
}
