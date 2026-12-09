import { useState } from 'react';
import { api } from './api.js';

export function PostForm({ board, session, post, parentId, onSaved }) {
  const [title, setTitle] = useState(post?.title || '');
  const [body, setBody] = useState(post?.body || '');
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const short = board.type === 'SHORT';
  const reply = Boolean(parentId || post?.parentId);
  const limit = short ? board.shortLimit : 10000;

  async function submit(event) {
    event.preventDefault();
    setPending(true);
    setError('');
    try {
      const saved = await api.savePost(board.slug, post?.id, { title, body, parentId }, session);
      onSaved(saved);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  return <form className="panel stack post-form" onSubmit={submit}>
    {!short && !reply && <label>제목<input required maxLength={150} value={title}
      onChange={(event) => setTitle(event.target.value)} /></label>}
    <label>본문{short ? <input required maxLength={limit} value={body} onChange={(event) => setBody(event.target.value)} />
      : <textarea required maxLength={limit} rows={reply ? 3 : 6} value={body}
        onChange={(event) => setBody(event.target.value)} />}</label>
    {short && <span className="muted">{body.length} / {limit}자</span>}
    {error && <p role="alert">{error}</p>}
    <button className="primary" disabled={pending}>{pending ? '저장 중' : '저장'}</button>
  </form>;
}
