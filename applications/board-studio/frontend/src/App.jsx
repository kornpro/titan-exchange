import { useState } from 'react';
import { Link, Route, Routes, useNavigate } from 'react-router-dom';
import { api } from './api.js';
import { boardTypes, pagingModes } from './boardOptions.js';
import { useLoad } from './useLoad.js';
import { BoardAdmin } from './BoardAdmin.jsx';
import { BoardList } from './BoardList.jsx';
import { PostDetail } from './PostDetail.jsx';

export function App({ allowRegistration = true }) {
  const [session, setSession] = useState(null);
  const [error, setError] = useState('');
  const initial = useLoad(api.session, 'session');
  const user = session || initial.value;

  async function logout() {
    try {
      setError('');
      await api.logout(user);
      setSession(await api.session());
    } catch (failure) {
      setError(failure.message);
    }
  }

  return <>
    <header className="topbar">
      <nav className="frame" aria-label="주 메뉴">
        <Link className="wordmark" to="/">게시판 스튜디오</Link>
        <span className="spacer" />
        {user?.admin && <Link to="/admin">게시판 관리</Link>}
        {user?.username ? <>
          <span className="muted account">{user.username}</span>
          <button className="quiet" onClick={logout}>로그아웃</button>
        </> : <Link to="/login">로그인</Link>}
      </nav>
    </header>
    <main className="frame main">
      {(initial.error || error) && <p role="alert">{initial.error || error}</p>}
      {user ? <Routes key={user.username || 'guest'}>
        <Route path="/" element={<Home admin={user.admin} />} />
        <Route path="/login" element={<Login session={user} onSession={setSession} allowRegistration={allowRegistration} />} />
        <Route path="/admin" element={user.admin ? <BoardAdmin session={user} /> : <p>관리자 로그인이 필요합니다.</p>} />
        <Route path="/boards/:slug" element={<BoardList session={user} />} />
        <Route path="/boards/:slug/posts/:id" element={<PostDetail session={user} />} />
        <Route path="*" element={<p>페이지를 찾을 수 없습니다. <Link to="/">홈으로</Link></p>} />
      </Routes> : initial.pending && <p role="status">연결하는 중입니다.</p>}
    </main>
  </>;
}

function Home({ admin }) {
  const { value, pending, error } = useLoad(api.boards, 'home');
  return <>
    <div className="page-heading"><h1>게시판</h1>{admin && <Link className="button" to="/admin">게시판 관리</Link>}</div>
    {pending && <p role="status">불러오는 중입니다.</p>}
    {error && <p role="alert">{error}</p>}
    {value?.length === 0 && <p className="panel muted">이 계정으로 볼 수 있는 게시판이 없습니다.</p>}
    <div className="cards">
      {value?.map((board) => <Link className="panel board-card" key={board.slug} to={'/boards/' + board.slug}>
        <strong>{board.name}</strong>
        <span className="muted">{boardTypes[board.type]} · {pagingModes[board.paging]}</span>
      </Link>)}
    </div>
  </>;
}

function Login({ session, onSession, allowRegistration }) {
  const navigate = useNavigate();
  const [register, setRegister] = useState(false);
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);

  async function submit(event) {
    event.preventDefault();
    setPending(true);
    setError('');
    const credentials = Object.fromEntries(new FormData(event.currentTarget));
    try {
      if (register) await api.register(credentials, session);
      await api.login(credentials, session);
      onSession(await api.session());
      navigate('/');
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  return <form className="panel stack narrow" onSubmit={submit}>
    <h1>{register ? '회원가입' : '로그인'}</h1>
    <label>아이디<input name="username" required autoComplete="username" maxLength={40} /></label>
    <label>비밀번호<input name="password" type="password" required minLength={register ? 10 : undefined}
      autoComplete={register ? 'new-password' : 'current-password'} /></label>
    {error && <p role="alert">{error}</p>}
    <div className="actions">
      <button className="primary" disabled={pending}>{register ? '가입하기' : '로그인'}</button>
      {allowRegistration && <button type="button" className="quiet" disabled={pending}
        onClick={() => { setRegister(!register); setError(''); }}>{register ? '로그인 화면' : '회원가입'}</button>}
    </div>
  </form>;
}
