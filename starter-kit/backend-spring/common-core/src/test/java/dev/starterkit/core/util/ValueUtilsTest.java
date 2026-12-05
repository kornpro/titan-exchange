package dev.starterkit.core.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Currency;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ValueUtilsTest {
    @Test
    void dateUsesExplicitZoneAndHandlesDaylightSaving() {
        Instant start = DateTimeUtils.startOfDay(LocalDate.of(2024, 3, 31), ZoneId.of("Europe/Paris"));
        assertEquals(DateTimeUtils.parseInstant("2024-03-30T23:00:00Z"), start);
        assertEquals("2024-03-31 00:00",
                DateTimeUtils.format(start, ZoneId.of("Europe/Paris"), "uuuu-MM-dd HH:mm", Locale.ROOT));
    }

    @Test
    void integerParsingAndExactConversionRejectOverflowAndFractions() {
        assertEquals(42, NumberUtils.parseInt(" 42 ").orElseThrow());
        assertTrue(NumberUtils.parseInt("2147483648").isEmpty());
        assertTrue(NumberUtils.parseInt(null).isEmpty());
        assertEquals(42, NumberUtils.toLongExact("42.0"));
        assertThrows(ArithmeticException.class, () -> NumberUtils.toLongExact("42.1"));
        assertThrows(ArithmeticException.class, () -> NumberUtils.toLongExact("9223372036854775808"));
    }

    @Test
    void monetaryRoundingIsExplicitAndOverflowFails() {
        assertEquals(124, MoneyUtils.toMinorUnits(new BigDecimal("1.235"), 2, RoundingMode.HALF_UP));
        assertEquals(new BigDecimal("-1.24"), MoneyUtils.fromMinorUnits(-124, 2));
        assertEquals("$1.24", MoneyUtils.format(new BigDecimal("1.24"), Currency.getInstance("USD"), Locale.US,
                RoundingMode.UNNECESSARY));
        assertThrows(ArithmeticException.class,
                () -> MoneyUtils.toMinorUnits(new BigDecimal("1.235"), 2, RoundingMode.UNNECESSARY));
        assertThrows(ArithmeticException.class,
                () -> MoneyUtils.toMinorUnits(new BigDecimal("9223372036854775808"), 0, RoundingMode.UNNECESSARY));
    }

    @Test
    void cryptographyMatchesKnownOutputsAndRejectsChangedSignatures() throws Exception {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                CryptoUtils.sha256Hex("abc".getBytes(StandardCharsets.US_ASCII)));
        byte[] body = "Hi There".getBytes(StandardCharsets.US_ASCII);
        var key = new SecretKeySpec(HexFormat.of().parseHex("0b".repeat(20)), "HmacSHA256");
        byte[] signature = CryptoUtils.hmacSha256(body, key);
        assertEquals("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
                HexFormat.of().formatHex(signature));
        assertTrue(CryptoUtils.verifyHmacSha256(body, key, signature));
        signature[0] ^= 1;
        assertFalse(CryptoUtils.verifyHmacSha256(body, key, signature));
    }

    @Test
    void identifiersUseExpectedRepresentations() {
        UUID id = IdUtils.uuid();
        assertEquals(4, id.version());
        String token = IdUtils.randomToken(32);
        assertEquals(32, Base64.getUrlDecoder().decode(token).length);
        assertFalse(token.contains("="));
        assertThrows(IllegalArgumentException.class, () -> IdUtils.randomToken(8));
    }
}
