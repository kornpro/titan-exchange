import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigationType, useParams, useSearchParams } from 'react-router-dom';
import { api } from './api.js';
import { boardTypes, pagingModes } from './boardOptions.js';
import { PostForm } from './PostForm.jsx';
import { useLoad } from './useLoad.js';

// Keep only the most recently visited list in this browser tab's memory.
let lastList;

export function clearRememberedList() {
  lastList = undefined;
}

export function BoardList({ session }) {
  const { slug } = useParams();
  const location = useLocation();
  const navigationType = useNavigationType();
  const [params] = useSearchParams();
  const search = params.get('q') || '';
  const page = params.get('page') || '1';
  const loadBoard = useCallback(() => api.board(slug), [slug]);
  const { value: board, pending, error } = useLoad(loadBoard, slug);

  if (pending) return <p role="status">게시판을 불러오는 중입니다.</p>;
  if (error) return <p role="alert">{error}</p>;

  return <BoardPosts key={location.key} board={board} session={session} search={search} page={page}
    historyKey={location.key} restore={navigationType === 'POP'} />;
}

function BoardPosts({ board, session, search, page, historyKey, restore }) {
  const [params, setParams] = useSearchParams();
  const [searchInput, setSearchInput] = useState(search);
  const [writing, setWriting] = useState(false);
  const [revision, setRevision] = useState(0);
  const [loadingMore, setLoadingMore] = useState(false);
  const [moreError, setMoreError] = useState('');
  const cached = restore && lastList?.key === historyKey && lastList?.user === session.username
    && lastList?.mode === board.paging && lastList?.pageSize === board.pageSize ? lastList : null;
  const [list, setList] = useState(cached?.list || null);
  const restored = useRef(cached);
  const marker = useRef(null);
  const nextRequest = useRef(null);
  const { slug, paging } = board;

  useEffect(() => {
    if (restored.current && revision === 0) {
      const y = restored.current.y;
      const frame = requestAnimationFrame(() => window.scrollTo(0, y));
      return () => cancelAnimationFrame(frame);
    }
    window.scrollTo(0, 0);
    const controller = new AbortController();
    setList(null);
    setMoreError('');
    api.posts(slug, { q: search, page: paging === 'NUMBER' ? page : null }, controller.signal)
      .then((value) => setList(value))
      .catch((error) => { if (error.name !== 'AbortError') setList({ error: error.message }); });
    return () => controller.abort();
  }, [slug, paging, page, search, revision]);

  useEffect(() => () => nextRequest.current?.abort(), []);

  const more = useCallback(async () => {
    if (!list?.nextCursor || nextRequest.current) return;
    const request = new AbortController();
    nextRequest.current = request;
    setLoadingMore(true);
    setMoreError('');
    try {
      const next = await api.posts(slug, { q: search, after: list.nextCursor }, request.signal);
      setList((current) => {
        const pinnedIds = new Set(next.pinned.map((post) => post.id));
        const existing = current.posts.filter((post) => !pinnedIds.has(post.id));
        const seen = new Set(existing.map((post) => post.id));
        return { ...next, posts: [...existing, ...next.posts.filter((post) => !seen.has(post.id))] };
      });
    } catch (error) {
      if (error.name !== 'AbortError') setMoreError(error.message);
    } finally {
      if (nextRequest.current === request) {
        nextRequest.current = null;
        if (!request.signal.aborted) setLoadingMore(false);
      }
    }
  }, [slug, search, list?.nextCursor]);

  useEffect(() => {
    if (paging !== 'SCROLL' || moreError || !list?.nextCursor || !marker.current
        || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver(([entry]) => { if (entry.isIntersecting) more(); },
      { rootMargin: '150px' });
    observer.observe(marker.current);
    return () => observer.disconnect();
  }, [paging, more, moreError, list?.nextCursor]);

  const address = '/boards/' + slug;

  function rememberList() {
    lastList = { key: historyKey, user: session.username, mode: paging, pageSize: board.pageSize,
      list, y: window.scrollY };
  }

  function searchPosts(event) {
    event.preventDefault();
    const value = searchInput.trim();
    setParams(value ? { q: value } : {});
  }

  function pageLink(number) {
    const next = new URLSearchParams(params);
    next.set('page', number);
    return address + '?' + next;
  }

  function created() {
    nextRequest.current?.abort();
    nextRequest.current = null;
    setLoadingMore(false);
    setWriting(false);
    restored.current = null;
    setRevision(revision + 1);
  }

  function row(post) {
    return <li className="post-row" key={post.id}>
      <Link to={address + '/posts/' + post.id} state={{ fromList: true }} onClick={rememberList}>
        {board.showNumbers && <span className="muted post-number">#{post.id}</span>}
        {post.deleted ? '삭제된 글' : (post.title || post.body)}
      </Link>
      <span className="muted row-meta">{post.acceptedAnswerId && '채택 완료 · '}{post.author}</span>
    </li>;
  }

  return <>
    <div className="page-heading">
      <div><p className="muted">{boardTypes[board.type]} · {pagingModes[paging]}</p><h1>{board.name}</h1></div>
      {board.canWrite && <button type="button" className="primary" onClick={() => setWriting(!writing)}>
        {writing ? '글쓰기 닫기' : '글쓰기'}
      </button>}
    </div>
    {writing && <PostForm board={board} session={session} onSaved={created} />}
    <form className="search actions" onSubmit={searchPosts}>
      <input aria-label="검색어" placeholder="제목 또는 본문 검색" value={searchInput}
        maxLength={100} onChange={(event) => setSearchInput(event.target.value)} />
      <button>검색</button>
    </form>
    {!list && <p role="status">글을 불러오는 중입니다.</p>}
    {list?.error && <p role="alert">{list.error}</p>}
    {list?.pinned?.length > 0 && <section className="panel post-panel"><h2>고정 공지</h2>
      <ul className="post-list">{list.pinned.map(row)}</ul></section>}
    {list?.posts && <section className="panel post-panel" aria-label="게시글 목록">
      {list.posts.length ? <ul className="post-list">{list.posts.map(row)}</ul>
        : <p className="muted empty">표시할 게시글이 없습니다.</p>}
    </section>}
    {paging === 'NUMBER' && list?.page != null && <nav className="pager actions" aria-label="페이지 이동">
      {list.page > 1 && <Link to={pageLink(1)}>처음</Link>}
      {list.page > 1 && <Link to={pageLink(list.page - 1)}>이전</Link>}
      {Array.from({ length: Math.min(5, list.totalPages) }, (_, index) => {
        const first = Math.max(1, Math.min(list.page - 2, list.totalPages - 4));
        const number = first + index;
        return <Link key={number} to={pageLink(number)} aria-current={number === list.page ? 'page' : undefined}>
          {number}
        </Link>;
      })}
      {list.page < list.totalPages && <Link to={pageLink(list.page + 1)}>다음</Link>}
      {list.page < list.totalPages && <Link to={pageLink(Math.min(list.totalPages, 2147483647))}>마지막</Link>}
    </nav>}
    {list?.nextCursor && <div ref={marker} className="pager stack">
      {moreError && <p role="alert">{moreError}</p>}
      <button type="button" onClick={more} disabled={loadingMore}>{loadingMore ? '불러오는 중' : '더 보기'}</button>
    </div>}
  </>;
}
