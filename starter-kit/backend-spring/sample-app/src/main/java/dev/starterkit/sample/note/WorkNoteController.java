package dev.starterkit.sample.note;

import java.util.List;
import java.util.UUID;

import dev.starterkit.core.api.ApiResponse;
import dev.starterkit.core.api.BusinessException;
import dev.starterkit.core.api.ErrorCode;
import dev.starterkit.core.page.PageResponseDto;
import dev.starterkit.core.util.IdUtils;
import dev.starterkit.sample.ApiPages;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/work-notes")
public class WorkNoteController {
    private final WorkNoteDao dao;

    public WorkNoteController(WorkNoteDao dao) {
        this.dao = dao;
    }

    @GetMapping
    public ApiResponse<PageResponseDto<WorkNote>> list(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(dao.findPage(ApiPages.request(page, size)));
    }

    @GetMapping("/search")
    public ApiResponse<List<WorkNote>> search(@RequestParam(required = false) Status status,
            @RequestParam(defaultValue = "20") int limit) {
        ApiPages.request(0, limit);
        return ApiResponse.ok(dao.search(status == null ? null : status.name(), limit));
    }

    @GetMapping("/{id}")
    public ApiResponse<WorkNote> get(@PathVariable UUID id) {
        return ApiResponse.ok(dao.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<WorkNote> create(@Valid @RequestBody NoteInput input) {
        WorkNote note = input.toNote(IdUtils.uuid());
        dao.insert(note);
        return ApiResponse.ok(note);
    }

    @PutMapping("/{id}")
    public ApiResponse<WorkNote> update(@PathVariable UUID id, @Valid @RequestBody NoteInput input) {
        WorkNote note = input.toNote(id);
        requireUpdatedRow(dao.update(note));
        return ApiResponse.ok(note);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable UUID id) {
        requireUpdatedRow(dao.deleteById(id));
        return ApiResponse.ok(null);
    }

    @PostMapping("/batch")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<BatchResult> batch(@Valid @RequestBody BatchInput input) {
        List<WorkNote> notes = input.notes().stream().map(note -> note.toNote(IdUtils.uuid())).toList();
        return ApiResponse.ok(new BatchResult(dao.insertBatch(notes)));
    }

    private static void requireUpdatedRow(int rows) {
        if (rows == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
    }

    public enum Status { OPEN, DONE }

    public record NoteInput(@NotBlank @Size(max = 120) String title, @NotNull Status status) {
        WorkNote toNote(UUID id) {
            return new WorkNote(id, title, status.name());
        }
    }

    public record BatchInput(@NotNull @Size(min = 1, max = 500) List<@NotNull @Valid NoteInput> notes) {}
    public record BatchResult(int inserted) {}
}
