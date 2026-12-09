package dev.boardstudio;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import static dev.boardstudio.BoardModels.*;

@RestController
@RequestMapping("/api")
class BoardController {
    private final BoardService boards;

    BoardController(BoardService boards) {
        this.boards = boards;
    }

    @GetMapping("/boards")
    List<BoardView> boards(Authentication user) {
        return boards.visibleBoards(user);
    }

    @GetMapping("/boards/{slug}")
    BoardView board(@PathVariable String slug, Authentication user) {
        return boards.board(slug, user);
    }

    @GetMapping("/admin/boards")
    List<Board> settings() {
        return boards.settings();
    }

    @PostMapping("/admin/boards")
    @ResponseStatus(HttpStatus.CREATED)
    Board createBoard(@RequestBody BoardSettings settings) {
        return boards.saveBoard(null, settings);
    }

    @PutMapping("/admin/boards/{slug}")
    Board updateBoard(@PathVariable String slug, @RequestBody BoardSettings settings) {
        return boards.saveBoard(slug, settings);
    }

    @GetMapping("/boards/{slug}/posts")
    PostPage posts(@PathVariable String slug, @RequestParam(defaultValue = "") String q,
                   @RequestParam(required = false) Integer page,
                   @RequestParam(required = false) Long after, Authentication user) {
        return boards.posts(slug, q, page, after, user);
    }

    @GetMapping("/boards/{slug}/posts/{id}")
    PostView post(@PathVariable String slug, @PathVariable long id, Authentication user) {
        return boards.detail(slug, id, user);
    }

    @GetMapping("/boards/{slug}/posts/{id}/replies")
    Replies replies(@PathVariable String slug, @PathVariable long id,
                    @RequestParam(required = false) Long after, Authentication user) {
        return boards.replies(slug, id, after, user);
    }

    @PostMapping("/boards/{slug}/posts")
    @ResponseStatus(HttpStatus.CREATED)
    PostView createPost(@PathVariable String slug, @RequestBody PostInput input, Authentication user) {
        return boards.create(slug, input, user);
    }

    @PutMapping("/boards/{slug}/posts/{id}")
    PostView editPost(@PathVariable String slug, @PathVariable long id,
                      @RequestBody PostInput input, Authentication user) {
        return boards.edit(slug, id, input, user);
    }

    @DeleteMapping("/boards/{slug}/posts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deletePost(@PathVariable String slug, @PathVariable long id, Authentication user) {
        boards.delete(slug, id, user);
    }

    @PutMapping("/boards/{slug}/posts/{id}/pin")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void pin(@PathVariable String slug, @PathVariable long id,
             @RequestParam boolean pinned, Authentication user) {
        boards.pin(slug, id, pinned, user);
    }

    @PutMapping("/boards/{slug}/posts/{id}/accept/{answerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(@PathVariable String slug, @PathVariable long id, @PathVariable long answerId,
                Authentication user) {
        boards.accept(slug, id, answerId, user);
    }
}
