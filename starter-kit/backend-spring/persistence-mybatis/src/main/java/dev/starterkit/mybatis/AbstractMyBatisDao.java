package dev.starterkit.mybatis;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import dev.starterkit.core.page.PageRequestDto;
import dev.starterkit.core.page.PageResponseDto;
import org.springframework.transaction.annotation.Transactional;

public abstract class AbstractMyBatisDao<T, ID> implements BaseDao<T, ID> {
    private final CrudMapper<T, ID> mapper;

    protected AbstractMyBatisDao(CrudMapper<T, ID> mapper) {
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<T> findById(ID id) {
        return Optional.ofNullable(mapper.findById(Objects.requireNonNull(id)));
    }

    /** Use findPage for tables that can grow without a fixed bound. */
    @Override
    @Transactional(readOnly = true)
    public List<T> findAll() {
        return mapper.findAll();
    }

    @Override
    @Transactional(readOnly = true)
    public long count() {
        return mapper.count();
    }

    @Override
    @Transactional
    public int insert(T entity) {
        return mapper.insert(Objects.requireNonNull(entity));
    }

    @Override
    @Transactional
    public int update(T entity) {
        return mapper.update(Objects.requireNonNull(entity));
    }

    @Override
    @Transactional
    public int deleteById(ID id) {
        return mapper.deleteById(Objects.requireNonNull(id));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponseDto<T> findPage(PageRequestDto request) {
        long total = count();
        List<T> items = total <= request.offset() ? List.of() : mapper.findPage(request.offset(), request.size());
        return PageResponseDto.of(items, request, total);
    }
}
