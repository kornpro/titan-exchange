package dev.starterkit.sample.note;

import java.util.List;
import java.util.UUID;

import dev.starterkit.mybatis.CrudMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WorkNoteMapper extends CrudMapper<WorkNote, UUID> {
    List<WorkNote> search(@Param("status") String status, @Param("limit") int limit);
    int insertBatch(@Param("notes") List<WorkNote> notes);
}
