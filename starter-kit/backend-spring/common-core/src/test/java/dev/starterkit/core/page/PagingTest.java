package dev.starterkit.core.page;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PagingTest {
    @Test
    void pageBoundsAndOverflowAreChecked() {
        assertEquals(40, new PageRequestDto(2, 20).offset());
        assertThrows(IllegalArgumentException.class, () -> new PageRequestDto(-1, 2));
        assertThrows(IllegalArgumentException.class, () -> new PageRequestDto(0, 101));
        assertThrows(IllegalArgumentException.class, () -> new PageRequestDto(Integer.MAX_VALUE, 2));
        assertEquals(Long.MAX_VALUE, PageResponseDto.of(List.of(), new PageRequestDto(0, 1),
                Long.MAX_VALUE).totalPages());
    }

    @Test
    void responseSnapshotsContentAndRoundsTotalPagesUp() {
        List<String> items = new ArrayList<>(List.of("x"));
        var page = PageResponseDto.of(items, new PageRequestDto(1, 2), 3);
        items.clear();
        assertEquals(List.of("x"), page.items());
        assertEquals(2, page.totalPages());
    }

    @Test
    void cursorUsesLastReturnedRowAndStopsAtFinalPage() {
        var request = new CursorRequestDto<Integer>(null, 2);
        assertEquals(3, request.fetchSize());
        var page = CursorResponseDto.of(List.of(1, 2, 3), request, n -> n);
        assertEquals(List.of(1, 2), page.items());
        assertEquals(2, page.nextCursor());
        assertNull(CursorResponseDto.of(List.of(3), request, n -> n).nextCursor());
        assertThrows(IllegalArgumentException.class, () -> new CursorRequestDto<>(null, 0));
        assertThrows(IllegalArgumentException.class, () -> CursorResponseDto.of(List.of(1, 2, 3, 4), request, n -> n));
    }
}
