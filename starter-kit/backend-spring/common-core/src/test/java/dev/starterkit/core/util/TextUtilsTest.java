package dev.starterkit.core.util;

import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;

import static org.junit.jupiter.api.Assertions.*;

class TextUtilsTest {
    @Test
    void jsonRoundTripsTypedPayloadsAndRejectsTrailingContent() {
        String json = JsonUtils.write(List.of(new Sample("메모")));
        assertEquals(List.of(new Sample("메모")), JsonUtils.read(json, new TypeReference<List<Sample>>() {}));
        assertEquals(new Sample("x"), JsonUtils.read("{\"text\":\"x\"}", Sample.class));
        assertThrows(JacksonException.class, () -> JsonUtils.read("1 2", Integer.class));
    }

    @Test
    void stripsAndNormalizesStringsWithoutSplittingSurrogates() {
        assertNull(StringUtils.trimToNull("  "));
        assertNull(StringUtils.trimToNull(null));
        assertEquals("é", StringUtils.trimToNull(" e\u0301 "));
        assertEquals("😀", StringUtils.truncate("😀a", 1));
        assertThrows(IllegalArgumentException.class, () -> StringUtils.truncate("a", -1));
    }

    @Test
    void masksShortAndMalformedSensitiveValues() {
        assertEquals("****5678", MaskingUtils.keepLast("12345678", 4));
        assertEquals("***", MaskingUtils.keepLast("123", 4));
        assertEquals("*", MaskingUtils.keepLast("😀", 0));
        assertEquals("***@example.org", MaskingUtils.email("sam@example.org"));
        assertEquals("*****", MaskingUtils.email("a@b@c"));
    }

    @Test
    void regexUsesWholeMatchOrFirstResultWithinItsLimit() {
        Pattern digits = Pattern.compile("[0-9]+");
        assertTrue(RegexUtils.matches(digits, "123", 3));
        assertFalse(RegexUtils.matches(digits, "1234", 3));
        assertFalse(RegexUtils.matches(digits, "a123", 4));
        assertEquals("123", RegexUtils.findFirst(digits, "a123", 4).orElseThrow());
        assertTrue(RegexUtils.findFirst(digits, null, 4).isEmpty());
    }

    record Sample(String text) {}
}
