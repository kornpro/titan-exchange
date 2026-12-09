import { useCallback, useEffect, useState } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import { api } from './api.js';
import { clearRememberedList } from './BoardList.jsx';
import { PostForm } from './PostForm.jsx';
import { useLoad } from './useLoad.js';

export function PostDetail({ session }) {
  const { slug, id } = useParams();
  const navigate = useNavigate();
  const fromList = useLocation().state?.fromList;
  const [revision, setRevision] = useState(0);
  const load = useCallback(() => Promise.all([api.board(slug), api.post(slug, id)]), [slug, id]);
  const { pending, value, error } = useLoad(load, slug + '/' + id + '/' + revision);
  useEffect(() => {
    window.scrollTo(0, 0);
  }, [slug, id]);

  function changed() {
    clearRememberedList();
    setRevision((current) => current + 1);
  }

  function removed() {
    clearRememberedList();
    navigate('/boards/' + slug, { replace: true });
  }

  return <>
    {fromList ? <button className="quiet back" onClick={() => navigate(-1)}>목록으로</button>
      : <Link className="back" to={'/boards/' + slug}>목록으로</Link>}
    {pending && <p role="status">글을 불러오는 중입니다.</p>}
    {error && <p role="alert">{error}</p>}
    {value && <PostNode key={slug + '/' + id + '/' + revision} board={value[0]} post={value[1]}
      root={value[1]} depth={0} session={session} onChanged={changed} onRemoved={removed} />}
  </>;
}

function PostNode({ board, post, root, depth, session, onChanged, onRemoved }) {
  const [editing, setEditing] = useState(false);
  const [replying, setReplying] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const isRoot = post.parentId == null;
  const canEdit = !post.deleted && (post.author === session.username || board.operator);
  const canReply = !post.deleted && board.canReply && depth < board.maxDepth && (board.type !== 'QA' || isRoot);
  const canAccept = !post.deleted && board.type === 'QA' && post.parentId === root.id
    && !root.deleted && (root.author === session.username || board.operator);

  async function act(operation, then = onChanged) {
    setError('');
    setBusy(true);
    try {
      await operation();
      then();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    if (window.confirm('이 글을 삭제할까요?')) {
      await act(() => api.deletePost(board.slug, post.id, session), isRoot && !post.hasReplies ? onRemoved : onChanged);
    }
  }

  const text = post.deleted ? '삭제된 글' : post.body;

  return <div className={depth > 0 ? 'thread-node' : ''}>
    <article className={depth === 0 ? 'panel post-detail' : 'reply'}>
      {depth === 0 && <h1>{post.deleted ? '삭제된 글' : post.title || (isRoot ? board.name : '답글')}</h1>}
      {!post.deleted && <p className="muted meta">{board.showNumbers && '#' + post.id + ' · '}{post.author} · {
        new Date(post.createdAt).toLocaleString('ko-KR')}{post.pinned && ' · 고정 공지'}
        {root.acceptedAnswerId === post.id && ' · 채택된 답변'}</p>}
      <p className="body">{text}</p>
      <div className="actions wrap">
        {canEdit && <><button className="quiet" onClick={() => setEditing(!editing)}>{editing ? '수정 닫기' : '수정'}</button>
          <button className="quiet danger" disabled={busy} onClick={remove}>삭제</button></>}
        {canReply && <button className="quiet" onClick={() => setReplying(!replying)}>
          {replying ? '답글 닫기' : board.type === 'QA' ? '답변 쓰기' : '답글 쓰기'}
        </button>}
        {board.type === 'NOTICE' && board.operator && !post.deleted && <button className="quiet" disabled={busy}
          onClick={() => act(() => api.pin(board.slug, post.id, !post.pinned, session))}>
          {post.pinned ? '고정 해제' : '공지 고정'}
        </button>}
        {canAccept && root.acceptedAnswerId !== post.id && <button className="quiet" disabled={busy}
          onClick={() => act(() => api.accept(board.slug, root.id, post.id, session))}>답변 채택</button>}
      </div>
      {error && <p role="alert">{error}</p>}
      {editing && <PostForm board={board} session={session} post={post} onSaved={onChanged} />}
      {replying && <PostForm board={board} session={session} parentId={post.id} onSaved={onChanged} />}
    </article>
    {post.hasReplies && <ReplyList board={board} post={post} root={root} depth={depth} session={session}
      onChanged={onChanged} onRemoved={onRemoved} />}
  </div>;
}

function ReplyList({ board, post, root, depth, session, onChanged, onRemoved }) {
  const [items, setItems] = useState(null);
  const [cursor, setCursor] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function load() {
    setBusy(true);
    setError('');
    try {
      const result = await api.replies(board.slug, post.id, cursor);
      setItems([...(items || []), ...result.posts]);
      setCursor(result.nextCursor);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <section className="replies" aria-label="답글">
    {error && <p role="alert">{error}</p>}
    {items?.map((item) => <PostNode key={item.id} board={board} post={item} root={root} depth={depth + 1}
      session={session} onChanged={onChanged} onRemoved={onRemoved} />)}
    {(!items || cursor) && <button className="quiet" disabled={busy} onClick={load}>
      {busy ? '불러오는 중' : items ? '답글 더 보기' : '답글 펼치기'}
    </button>}
  </section>;
}
