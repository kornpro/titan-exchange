package dev.starterkit.mybatis;

import java.util.List;

import org.apache.ibatis.annotations.Param;

/** Define these statements explicitly in each concrete mapper's XML namespace. */
public interface CrudMapper<T, ID> {
    T findById(@Param("id") ID id);
    List<T> findAll();
    long count();
    int insert(@Param("entity") T entity);
    int update(@Param("entity") T entity);
    int deleteById(@Param("id") ID id);
    List<T> findPage(@Param("offset") int offset, @Param("limit") int limit);
}
