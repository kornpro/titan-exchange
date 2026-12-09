import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from './api.js';
import { accessLabels, boardTypes, defaultBoardSettings, pagingModes } from './boardOptions.js';
import { useLoad } from './useLoad.js';

export function BoardAdmin({ session }) {
  const [editing, setEditing] = useState(null);
  const [revision, setRevision] = useState(0);
  const [notice, setNotice] = useState('');
  const { value, pending, error } = useLoad(api.settings, revision);

  function saved(board) {
    setRevision(revision + 1);
    setEditing(board);
    setNotice(board.name + ' 설정을 저장했습니다.');
  }

  return <>
    <div className="page-heading"><h1>게시판 관리</h1>
      <button type="button" onClick={() => { setEditing(null); setNotice(''); }}>새 게시판</button>
    </div>
    <div className="admin-grid">
      <section className="panel stack">
        <h2>게시판 목록</h2>
        {pending && <p role="status">불러오는 중입니다.</p>}
        {error && <p role="alert">{error}</p>}
        {value?.length === 0 && <p className="muted">등록된 게시판이 없습니다.</p>}
        {value?.map((board) => <button className="admin-row" key={board.slug}
          aria-current={editing?.slug === board.slug}
          onClick={() => { setEditing(board); setNotice(''); }}>
          <strong>{board.name}</strong>
          <span>{boardTypes[board.type]} · {pagingModes[board.paging]} · {board.active ? '공개' : '비활성'}</span>
        </button>)}
      </section>
      <BoardForm key={editing?.slug || 'new'} board={editing} session={session} onSaved={saved} notice={notice} />
    </div>
  </>;
}

function BoardForm({ board, session, onSaved, notice }) {
  const [form, setForm] = useState(() => board || { ...defaultBoardSettings });
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const noticeType = form.type === 'NOTICE';

  function change(event) {
    const { name, value, checked, type } = event.target;
    setForm({ ...form, [name]: type === 'checkbox' ? checked : value });
  }

  async function submit(event) {
    event.preventDefault();
    setPending(true);
    setError('');
    try {
      const payload = { ...form, pageSize: Number(form.pageSize), shortLimit: Number(form.shortLimit),
        maxDepth: Number(form.maxDepth), writeAccess: noticeType ? 'OPERATOR' : form.writeAccess };
      const saved = await api.saveBoard(payload, board?.slug, session);
      setForm(saved);
      onSaved(saved);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  const options = { MEMBER: accessLabels.MEMBER, OPERATOR: accessLabels.OPERATOR };

  return <form className="panel stack" onSubmit={submit}>
    <h2>{board ? '게시판 수정' : '새 게시판'}</h2>
    <fieldset><legend>기본 정보</legend>
      <label>게시판 이름<input required name="name" value={form.name} onChange={change} maxLength={80} /></label>
      <label>주소<input required name="slug" value={form.slug} onChange={change}
        pattern="[a-z0-9]+(-[a-z0-9]+)*" maxLength={60} disabled={Boolean(board)} /></label>
      <small className="muted">/boards/{form.slug || 'support'}</small>
      <Select label="게시판 유형" name="type" choices={boardTypes} value={form.type} onChange={change} />
      {form.type === 'SHORT' && <label>단답 최대 글자 수<input required type="number" name="shortLimit"
        min="1" max="500" value={form.shortLimit} onChange={change} /></label>}
      {form.type === 'THREAD' && <label>최대 답글 깊이<input required type="number" name="maxDepth"
        min="1" max="5" value={form.maxDepth} onChange={change} /></label>}
    </fieldset>
    <fieldset><legend>접근 권한</legend>
      <Select label="읽기" name="readAccess" choices={accessLabels} value={form.readAccess} onChange={change} />
      <Select label="쓰기" name="writeAccess" choices={options} value={noticeType ? 'OPERATOR' : form.writeAccess}
        onChange={change} disabled={noticeType} />
      {['THREAD', 'QA'].includes(form.type) && <Select label="답글" name="replyAccess" choices={options}
        value={form.replyAccess} onChange={change} />}
      <label>운영자 아이디<input name="moderator" value={form.moderator || ''} onChange={change}
        placeholder="쉼표로 구분 · 예: support, helpdesk" maxLength={840} /></label>
    </fieldset>
    <fieldset><legend>목록 표시</legend>
      <Select label="목록 표시 방식" name="paging" choices={pagingModes} value={form.paging} onChange={change} />
      <label>한 번에 표시할 글 수<input type="number" required name="pageSize" min="1" max="50"
        value={form.pageSize} onChange={change} /></label>
      <label className="check"><input type="checkbox" name="showNumbers" checked={form.showNumbers}
        onChange={change} /> 게시글 번호 표시</label>
      <div className="preview muted">목록 미리 보기<br />{form.showNumbers ? '#101 · ' : ''}예시 게시글
        <br />{form.paging === 'NUMBER' ? '1 · 2 · 3' : pagingModes[form.paging]}</div>
    </fieldset>
    <label className="check"><input type="checkbox" name="active" checked={form.active} onChange={change} /> 공개</label>
    {error && <p role="alert">{error}</p>}
    {notice && <p role="status">{notice}</p>}
    <div className="actions">
      <button className="primary" disabled={pending}>{pending ? '저장 중' : '저장'}</button>
      {board?.active && <Link to={'/boards/' + board.slug}>게시판 열기</Link>}
    </div>
  </form>;
}

function Select({ label, choices, ...props }) {
  return <label>{label}<select {...props}>
    {Object.entries(choices).map(([value, text]) => <option key={value} value={value}>{text}</option>)}
  </select></label>;
}
