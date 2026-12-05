package dev.starterkit.sample.note;

import java.util.List;
import java.util.UUID;

import dev.starterkit.core.util.CollectionUtils;
import dev.starterkit.mybatis.AbstractMyBatisDao;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class WorkNoteDao extends AbstractMyBatisDao<WorkNote, UUID> {
    private static final int BATCH_SIZE = 100;
    private final WorkNoteMapper mapper;

    public WorkNoteDao(WorkNoteMapper mapper) {
        super(mapper);
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public List<WorkNote> search(String status, int limit) {
        return mapper.search(status, limit);
    }

    @Transactional
    public int insertBatch(List<WorkNote> notes) {
        int inserted = 0;
        for (List<WorkNote> chunk : CollectionUtils.partition(notes, BATCH_SIZE)) {
            inserted += mapper.insertBatch(chunk);
        }
        return inserted;
    }
}
