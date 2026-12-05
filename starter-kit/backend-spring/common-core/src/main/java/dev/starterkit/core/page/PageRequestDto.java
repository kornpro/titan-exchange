package dev.starterkit.core.page;

public record PageRequestDto(int page, int size) {
    public static final int MAX_SIZE = 100;

    public PageRequestDto {
        if (page < 0 || size < 1 || size > MAX_SIZE || (long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Expected a nonnegative page, size 1–100 and a 32-bit offset");
        }
    }

    public int offset() {
        return page * size;
    }
}
