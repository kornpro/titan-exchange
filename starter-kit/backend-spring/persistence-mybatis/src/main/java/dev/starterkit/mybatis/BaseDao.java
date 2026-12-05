package dev.starterkit.mybatis;

import java.util.List;
import java.util.Optional;

import dev.starterkit.core.page.PageRequestDto;
import dev.starterkit.core.page.PageResponseDto;

public interface BaseDao<T, ID> {
    Optional<T> findById(ID id);
    List<T> findAll();
    long count();
    int insert(T entity);
    int update(T entity);
    int deleteById(ID id);
    PageResponseDto<T> findPage(PageRequestDto request);
}
