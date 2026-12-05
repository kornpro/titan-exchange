package dev.starterkit.sample.project;

import java.util.List;

import dev.starterkit.jpa.BaseJpaRepository;
import org.springframework.data.domain.Limit;
import org.springframework.transaction.annotation.Transactional;

public interface ProjectRepository extends BaseJpaRepository<Project, Long> {
    @Transactional(readOnly = true)
    List<Project> findByIdGreaterThanOrderByIdAsc(long after, Limit limit);
}
