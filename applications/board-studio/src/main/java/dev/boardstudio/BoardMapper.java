package dev.boardstudio;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import static dev.boardstudio.BoardModels.*;

@Mapper
interface BoardMapper {
    List<Board> boards();
    Board board(String slug);
    Board lockBoard(String slug);
    Long createBoard(BoardSettings settings);
    int updateBoard(long id, BoardSettings settings);
    void removeModerator(long boardId);
    void addModerator(long boardId, String username);
    boolean boardHasPosts(long boardId);

    Post post(long boardId, long id);
    long createPost(long boardId, Long parentId, String author, String title, String body);
    void updatePost(long boardId, long id, String title, String body);
    void deletePost(long boardId, long id);
    void pinPost(long boardId, long id, boolean pinned);

    List<Post> roots(long boardId, String query, Post after, long offset, int limit);
    long countRoots(long boardId, String query);
    List<Post> pinned(long boardId, String query);
    List<Post> replies(long boardId, long parentId, Long after, int limit);
    void acceptAnswer(long questionId, long answerId, String acceptedBy);
    void removeAcceptance(long id);

    Account account(String username);
    int createAccount(String username, String passwordHash, boolean admin);
}
