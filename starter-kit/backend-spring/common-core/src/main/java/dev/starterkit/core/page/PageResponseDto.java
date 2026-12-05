package dev.starterkit.core.page;

import java.util.List;

public record PageResponseDto<T>(List<T> items, int page, int size, long totalElements, long totalPages) {
    public static <T> PageResponseDto<T> of(List<T> items, PageRequestDto request, long totalElements) {
        if (totalElements < 0) {
            throw new IllegalArgumentException("Total elements cannot be negative");
        }
        long totalPages = totalElements == 0 ? 0 : (totalElements - 1) / request.size() + 1;
        return new PageResponseDto<>(items, request.page(), request.size(), totalElements, totalPages);
    }

    public PageResponseDto {
        items = List.copyOf(items);
    }
}
