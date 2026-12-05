package dev.starterkit.core.page;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** The extra fetched row indicates another page. The cursor belongs to the last returned row. */
public record CursorResponseDto<T, C>(List<T> items, C nextCursor) {
    public CursorResponseDto {
        items = List.copyOf(items);
    }

    public static <T, C> CursorResponseDto<T, C> of(List<T> fetched, CursorRequestDto<C> request,
            Function<T, C> cursorFor) {
        if (fetched.size() > request.fetchSize()) {
            throw new IllegalArgumentException("Query must limit results to the requested fetch size");
        }
        if (fetched.size() <= request.size()) {
            return new CursorResponseDto<>(fetched, null);
        }
        List<T> page = fetched.subList(0, request.size());
        return new CursorResponseDto<>(page, Objects.requireNonNull(cursorFor.apply(page.getLast())));
    }
}
