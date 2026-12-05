package dev.starterkit.sample;

import dev.starterkit.core.api.BusinessException;
import dev.starterkit.core.api.ErrorCode;
import dev.starterkit.core.page.PageRequestDto;

public final class ApiPages {
    private ApiPages() {}

    public static PageRequestDto request(int page, int size) {
        try {
            return new PageRequestDto(page, size);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }
}
