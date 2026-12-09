package dev.boardstudio;

import java.util.Arrays;
import java.util.List;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static dev.boardstudio.BoardModels.*;
import static org.springframework.http.HttpStatus.*;

@Service
class BoardService {
    private static final int REPLY_PAGE_SIZE = 10;
    private final BoardMapper mapper;
    private final AccountDirectory accounts;

    BoardService(BoardMapper mapper, AccountDirectory accounts) {
        this.mapper = mapper;
        this.accounts = accounts;
    }

    List<Board> settings() {
        return mapper.boards();
    }

    List<BoardView> visibleBoards(Authentication user) {
        return mapper.boards().stream()
                .filter(board -> board.active() && allowed(board.readAccess(), board, user))
                .map(board -> view(board, user)).toList();
    }

    BoardView board(String slug, Authentication user) {
        return view(readable(slug, user), user);
    }

    @Transactional
    Board saveBoard(String slug, BoardSettings input) {
        if (input.type() == null || input.paging() == null || input.readAccess() == null
                || input.writeAccess() == null || input.replyAccess() == null
                || input.writeAccess() == Access.PUBLIC || input.replyAccess() == Access.PUBLIC) {
            throw bad("게시판 유형, 목록 방식과 권한을 선택하세요.");
        }
        String address = slug == null ? clean(input.slug()) : slug;
        if (!address.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || address.length() > 60) {
            throw bad("주소는 60자 이내의 영문 소문자, 숫자, 하이픈으로 입력하세요.");
        }
        String name = required(input.name(), 80, "게시판 이름");
        String moderator = clean(input.moderator());
        List<String> moderators = moderators(moderator);
        if (moderators.size() > 20 || moderators.stream().anyMatch(nameToCheck -> !accounts.exists(nameToCheck))) {
            throw bad("등록된 운영자 아이디를 최대 20개까지 입력하세요.");
        }
        BoardSettings settings = new BoardSettings(address, name, input.type(), input.paging(),
                range(input.pageSize(), 1, 50, "페이지 크기"), input.showNumbers(), input.active(),
                input.readAccess(), input.type() == BoardType.NOTICE ? Access.OPERATOR : input.writeAccess(),
                input.replyAccess(), range(input.shortLimit(), 1, 500, "단답 길이"),
                range(input.maxDepth(), 1, 5, "답글 깊이"), moderator);
        long id;
        if (slug == null) {
            Long insertedId = mapper.createBoard(settings);
            if (insertedId == null) {
                throw new ResponseStatusException(CONFLICT, "이미 사용 중인 주소입니다.");
            }
            id = insertedId;
        } else {
            Board current = lock(slug);
            if (current.type() != settings.type() && mapper.boardHasPosts(current.id())) {
                throw new ResponseStatusException(CONFLICT, "글이 있는 게시판은 유형을 변경할 수 없습니다.");
            }
            id = current.id();
            mapper.updateBoard(id, settings);
            mapper.removeModerator(id);
        }
        for (String account : moderators) {
            mapper.addModerator(id, account);
        }
        return mapper.board(address);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PostPage posts(String slug, String query, Integer page, Long afterId, Authentication user) {
        Board board = readable(slug, user);
        String search = clean(query);
        if (search.length() > 100) {
            throw bad("검색어는 100자 이내로 입력하세요.");
        }
        List<PostView> pinned = views(mapper.pinned(board.id(), search));
        int size = board.pageSize();
        if (board.paging() == Paging.NUMBER) {
            int requested = page == null ? 1 : page;
            if (requested < 1 || afterId != null) {
                throw bad("올바른 페이지 번호를 입력하세요.");
            }
            long count = mapper.countRoots(board.id(), search);
            long total = Math.max(1, Math.ceilDiv(count, size));
            int actual = (int) Math.min(requested, total);
            long offset = (actual - 1L) * size;
            return new PostPage(views(mapper.roots(board.id(), search, null, offset, size)),
                    pinned, actual, total, null);
        }
        if (page != null) {
            throw bad("이 게시판은 다음 글 기준으로 조회합니다.");
        }
        Post after = afterId == null ? null : post(board, afterId);
        if (after != null && after.parentId() != null) {
            throw bad("목록의 원글 번호를 기준으로 조회하세요.");
        }
        List<Post> items = mapper.roots(board.id(), search, after, 0, size + 1);
        return new PostPage(views(items.stream().limit(size).toList()), pinned,
                null, null, nextCursor(items, size));
    }

    PostView detail(String slug, long id, Authentication user) {
        Post post = post(readable(slug, user), id);
        if (post.deleted() && !post.hasReplies()) {
            throw missing("게시글");
        }
        return PostView.of(post);
    }

    Replies replies(String slug, long parentId, Long after, Authentication user) {
        Board board = readable(slug, user);
        post(board, parentId);
        if (after != null && !Long.valueOf(parentId).equals(post(board, after).parentId())) {
            throw bad("이 답글 목록의 글 번호를 기준으로 조회하세요.");
        }
        List<Post> items = mapper.replies(board.id(), parentId, after, REPLY_PAGE_SIZE + 1);
        return new Replies(views(items.stream().limit(REPLY_PAGE_SIZE).toList()),
                nextCursor(items, REPLY_PAGE_SIZE));
    }

    @Transactional
    PostView create(String slug, PostInput input, Authentication user) {
        Board board = writableBoard(slug, user);
        if (input.parentId() == null) {
            require(allowed(board.writeAccess(), board, user));
        } else {
            require(board.type().supportsReplies() && allowed(board.replyAccess(), board, user));
            Post parent = livePost(board, input.parentId());
            int depth = 1;
            for (Long ancestor = parent.parentId(); ancestor != null; depth++) {
                ancestor = post(board, ancestor).parentId();
            }
            if (depth > view(board, user).maxDepth()) {
                throw bad("답글을 달 수 있는 최대 깊이에 도달했습니다.");
            }
        }
        String title = title(board, input, input.parentId() != null);
        String body = body(board, input);
        long id = mapper.createPost(board.id(), input.parentId(), user.getName(), title, body);
        return PostView.of(post(board, id));
    }

    @Transactional
    PostView edit(String slug, long id, PostInput input, Authentication user) {
        Board board = writableBoard(slug, user);
        Post post = livePost(board, id);
        require(operator(board, user) || post.author().equals(username(user)));
        mapper.updatePost(board.id(), id, title(board, input, post.parentId() != null), body(board, input));
        return PostView.of(post(board, id));
    }

    @Transactional
    void delete(String slug, long id, Authentication user) {
        Board board = writableBoard(slug, user);
        Post post = livePost(board, id);
        require(operator(board, user) || post.author().equals(username(user)));
        mapper.removeAcceptance(id);
        mapper.deletePost(board.id(), id);
    }

    @Transactional
    void pin(String slug, long id, boolean pinned, Authentication user) {
        Board board = writableBoard(slug, user);
        require(operator(board, user));
        Post post = livePost(board, id);
        if (board.type() != BoardType.NOTICE || post.parentId() != null) {
            throw bad("공지형 게시판의 원글만 고정할 수 있습니다.");
        }
        mapper.pinPost(board.id(), id, pinned);
    }

    @Transactional
    void accept(String slug, long questionId, long answerId, Authentication user) {
        Board board = writableBoard(slug, user);
        Post question = livePost(board, questionId);
        require(operator(board, user) || question.author().equals(username(user)));
        Post answer = livePost(board, answerId);
        if (board.type() != BoardType.QA || question.parentId() != null
                || !Long.valueOf(questionId).equals(answer.parentId())) {
            throw bad("해당 질문에 달린 답변을 선택하세요.");
        }
        mapper.acceptAnswer(questionId, answerId, user.getName());
    }

    private Board writableBoard(String slug, Authentication user) {
        require(username(user) != null);
        lock(slug);
        return readable(slug, user);
    }

    private Board lock(String slug) {
        Board board = mapper.lockBoard(slug);
        if (board == null) {
            throw missing("게시판");
        }
        return board;
    }

    private Board readable(String slug, Authentication user) {
        Board board = mapper.board(slug);
        if (board == null || !board.active()) {
            throw missing("게시판");
        }
        require(allowed(board.readAccess(), board, user));
        return board;
    }

    private BoardView view(Board board, Authentication user) {
        return new BoardView(board.slug(), board.name(), board.type(), board.paging(),
                board.pageSize(), board.showNumbers(), board.shortLimit(),
                board.type() == BoardType.QA ? 1 : board.maxDepth(),
                allowed(board.writeAccess(), board, user),
                board.type().supportsReplies() && allowed(board.replyAccess(), board, user),
                operator(board, user));
    }

    private Post post(Board board, long id) {
        Post post = mapper.post(board.id(), id);
        if (post == null) {
            throw missing("게시글");
        }
        return post;
    }

    private Post livePost(Board board, long id) {
        Post post = post(board, id);
        if (post.deleted()) {
            throw missing("게시글");
        }
        return post;
    }

    private boolean allowed(Access access, Board board, Authentication user) {
        return switch (access) {
            case PUBLIC -> true;
            case MEMBER -> username(user) != null;
            case OPERATOR -> operator(board, user);
        };
    }

    private boolean operator(Board board, Authentication user) {
        String username = username(user);
        return username != null && (moderators(board.moderator()).contains(username)
                || user.getAuthorities().stream().anyMatch(role -> role.getAuthority().equals("ROLE_ADMIN")));
    }

    static String username(Authentication user) {
        return user == null || user instanceof AnonymousAuthenticationToken ? null : user.getName();
    }

    private String title(Board board, PostInput input, boolean reply) {
        return reply || board.type() == BoardType.SHORT ? null : required(input.title(), 150, "제목");
    }

    private String body(Board board, PostInput input) {
        return required(input.body(), board.type() == BoardType.SHORT ? board.shortLimit() : 10_000, "본문");
    }

    private static List<PostView> views(List<Post> posts) {
        return posts.stream().map(PostView::of).toList();
    }

    private static String nextCursor(List<Post> posts, int limit) {
        return posts.size() > limit ? Long.toString(posts.get(limit - 1).id()) : null;
    }

    private static List<String> moderators(String names) {
        return Arrays.stream(clean(names).split(",")).map(String::strip)
                .filter(name -> !name.isEmpty()).distinct().toList();
    }

    private static String clean(String input) {
        return input == null ? "" : input.strip();
    }

    private static String required(String input, int max, String label) {
        String value = clean(input);
        if (value.isEmpty() || value.length() > max) {
            throw bad(label + "을(를) 1~" + max + "자로 입력하세요.");
        }
        return value;
    }

    private static int range(Integer value, int min, int max, String label) {
        if (value == null || value < min || value > max) {
            throw bad(label + "는 " + min + "~" + max + " 범위여야 합니다.");
        }
        return value;
    }

    private static void require(boolean allowed) {
        if (!allowed) {
            throw new ResponseStatusException(FORBIDDEN, "이 작업을 수행할 권한이 없습니다.");
        }
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(BAD_REQUEST, message);
    }

    private static ResponseStatusException missing(String label) {
        return new ResponseStatusException(NOT_FOUND, label + "을(를) 찾을 수 없습니다.");
    }
}
