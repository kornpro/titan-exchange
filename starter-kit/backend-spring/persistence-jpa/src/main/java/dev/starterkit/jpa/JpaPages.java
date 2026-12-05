package dev.starterkit.jpa;

import dev.starterkit.core.page.PageRequestDto;
import dev.starterkit.core.page.PageResponseDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

public final class JpaPages {
    private JpaPages() {}

    public static PageRequest toPageable(PageRequestDto request, Sort stableSort) {
        return PageRequest.of(request.page(), request.size(), stableSort);
    }

    public static <T> PageResponseDto<T> from(Page<T> page) {
        return PageResponseDto.of(page.getContent(), new PageRequestDto(page.getNumber(), page.getSize()),
                page.getTotalElements());
    }
}
