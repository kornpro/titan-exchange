package dev.starterkit.sample.project;

import java.time.Instant;

import dev.starterkit.core.api.ApiResponse;
import dev.starterkit.core.api.BusinessException;
import dev.starterkit.core.api.ErrorCode;
import dev.starterkit.core.page.CursorRequestDto;
import dev.starterkit.core.page.CursorResponseDto;
import dev.starterkit.core.page.PageResponseDto;
import dev.starterkit.jpa.JpaPages;
import dev.starterkit.sample.ApiPages;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectRepository repository;

    public ProjectController(ProjectRepository repository) {
        this.repository = repository;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ProjectView> create(@Valid @RequestBody CreateProject input) {
        return ApiResponse.ok(ProjectView.from(repository.save(new Project(input.name()))));
    }

    @GetMapping("/{id}")
    public ApiResponse<ProjectView> get(@PathVariable long id) {
        Project project = repository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return ApiResponse.ok(ProjectView.from(project));
    }

    @GetMapping
    public ApiResponse<PageResponseDto<ProjectView>> list(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        var pageable = JpaPages.toPageable(ApiPages.request(page, size), Sort.by("id"));
        return ApiResponse.ok(JpaPages.from(repository.findAll(pageable).map(ProjectView::from)));
    }

    @GetMapping("/scroll")
    public ApiResponse<CursorResponseDto<ProjectView, Long>> scroll(
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "20") int size) {
        if (after < 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        var request = new CursorRequestDto<>(after, ApiPages.request(0, size).size());
        var projects = repository.findByIdGreaterThanOrderByIdAsc(request.after(), Limit.of(request.fetchSize()))
                .stream().map(ProjectView::from).toList();
        return ApiResponse.ok(CursorResponseDto.of(projects, request, ProjectView::id));
    }

    public record CreateProject(@NotBlank @Size(max = 100) String name) {}

    public record ProjectView(long id, String name, Instant createdAt, Instant updatedAt) {
        static ProjectView from(Project project) {
            return new ProjectView(project.getId(), project.getName(), project.getCreatedAt(), project.getUpdatedAt());
        }
    }
}
