package dev.starterkit.core.page;

/** A null cursor starts at the beginning of the chosen stable ordering. */
public record CursorRequestDto<C>(C after, int size) {
    public CursorRequestDto {
        if (size < 1 || size > PageRequestDto.MAX_SIZE) {
            throw new IllegalArgumentException("Cursor page size must be 1–100");
        }
    }

    public int fetchSize() {
        return size + 1;
    }
}
