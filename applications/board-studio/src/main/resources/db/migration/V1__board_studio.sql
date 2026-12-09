CREATE TABLE accounts (
    username varchar(40) PRIMARY KEY,
    password_hash text NOT NULL,
    admin boolean NOT NULL DEFAULT false
);

CREATE TABLE boards (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    slug varchar(60) UNIQUE NOT NULL,
    name varchar(80) NOT NULL,
    type varchar(15) NOT NULL CHECK (type IN ('BASIC', 'SHORT', 'THREAD', 'NOTICE', 'QA')),
    paging varchar(15) NOT NULL CHECK (paging IN ('NUMBER', 'MORE', 'SCROLL')),
    page_size integer NOT NULL CHECK (page_size BETWEEN 1 AND 50),
    show_numbers boolean NOT NULL,
    active boolean NOT NULL,
    read_access varchar(12) NOT NULL CHECK (read_access IN ('PUBLIC', 'MEMBER', 'OPERATOR')),
    write_access varchar(12) NOT NULL CHECK (write_access IN ('MEMBER', 'OPERATOR')),
    reply_access varchar(12) NOT NULL CHECK (reply_access IN ('MEMBER', 'OPERATOR')),
    short_limit integer NOT NULL CHECK (short_limit BETWEEN 1 AND 500),
    max_depth integer NOT NULL CHECK (max_depth BETWEEN 1 AND 5)
);

CREATE TABLE board_moderators (
    board_id bigint REFERENCES boards(id),
    username varchar(40) REFERENCES accounts(username),
    PRIMARY KEY (board_id, username)
);

CREATE TABLE posts (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    board_id bigint NOT NULL REFERENCES boards(id),
    parent_id bigint,
    author varchar(40) NOT NULL REFERENCES accounts(username),
    title varchar(150),
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz,
    deleted boolean NOT NULL DEFAULT false,
    pinned boolean NOT NULL DEFAULT false,
    UNIQUE (board_id, id),
    FOREIGN KEY (board_id, parent_id) REFERENCES posts(board_id, id),
    CHECK (NOT pinned OR (parent_id IS NULL AND NOT deleted))
);

CREATE INDEX posts_root_order ON posts(board_id, created_at DESC, id DESC)
    WHERE parent_id IS NULL AND NOT pinned;
CREATE INDEX posts_replies_order ON posts(board_id, parent_id, id)
    WHERE parent_id IS NOT NULL;

CREATE TABLE accepted_answers (
    question_id bigint PRIMARY KEY REFERENCES posts(id),
    answer_id bigint UNIQUE NOT NULL REFERENCES posts(id),
    accepted_by varchar(40) NOT NULL REFERENCES accounts(username),
    accepted_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
