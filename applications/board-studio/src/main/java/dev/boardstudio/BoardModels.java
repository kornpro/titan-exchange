package dev.boardstudio;

import java.time.OffsetDateTime;
import java.util.List;

final class BoardModels {
    enum BoardType {
        BASIC, SHORT, THREAD, NOTICE, QA;

        boolean supportsReplies() {
            return this == THREAD || this == QA;
        }
    }

    enum Paging { NUMBER, MORE, SCROLL }
    enum Access { PUBLIC, MEMBER, OPERATOR }

    record Board(long id, String slug, String name, BoardType type, Paging paging,
                 int pageSize, boolean showNumbers, boolean active, Access readAccess,
                 Access writeAccess, Access replyAccess, int shortLimit, int maxDepth,
                 String moderator) {}

    record BoardSettings(String slug, String name, BoardType type, Paging paging,
                         Integer pageSize, boolean showNumbers, boolean active,
                         Access readAccess, Access writeAccess, Access replyAccess,
                         Integer shortLimit, Integer maxDepth, String moderator) {}

    record BoardView(String slug, String name, BoardType type, Paging paging, int pageSize,
                     boolean showNumbers, int shortLimit, int maxDepth,
                     boolean canWrite, boolean canReply, boolean operator) {}

    record Post(long id, long boardId, Long parentId, String author, String title,
                String body, OffsetDateTime createdAt, boolean deleted, boolean pinned,
                boolean hasReplies, Long acceptedAnswerId) {}

    record PostView(String id, String parentId, String author, String title,
                    String body, OffsetDateTime createdAt, boolean deleted, boolean pinned,
                    boolean hasReplies, String acceptedAnswerId) {
        static PostView of(Post post) {
            return new PostView(Long.toString(post.id()), idOf(post.parentId()),
                    post.deleted() ? null : post.author(), post.deleted() ? null : post.title(),
                    post.deleted() ? null : post.body(), post.createdAt(), post.deleted(),
                    post.pinned(), post.hasReplies(), idOf(post.acceptedAnswerId()));
        }

        private static String idOf(Long id) {
            return id == null ? null : id.toString();
        }
    }

    record PostInput(String title, String body, Long parentId) {}
    record PostPage(List<PostView> posts, List<PostView> pinned, Integer page, Long totalPages,
                    String nextCursor) {}
    record Replies(List<PostView> posts, String nextCursor) {}
    record Account(String username, String passwordHash, boolean admin) {}
    record Credentials(String username, String password) {}

    private BoardModels() {}
}
