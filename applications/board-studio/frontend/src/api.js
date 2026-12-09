// The only file that knows HTTP paths, JSON and the session's CSRF header.
const authPath = import.meta.env.VITE_AUTH_PATH || '/api';

async function request(path, { method = 'GET', body, session, signal } = {}) {
  const headers = new Headers();
  if (session) headers.set(session.csrfHeader, session.csrfToken);
  if (body && !(body instanceof URLSearchParams)) {
    headers.set('Content-Type', 'application/json');
    body = JSON.stringify(body);
  }

  const response = await fetch(path, { method, headers, body, signal, cache: 'no-store' });
  const isJson = response.headers.get('Content-Type')?.includes('json');
  const data = isJson ? await response.json() : null;
  if (response.ok) return data;

  const messages = { 400: '입력값을 확인하세요.', 401: '로그인이 필요하거나 로그인 정보가 올바르지 않습니다.',
    403: '이 작업을 수행할 권한이 없습니다.', 404: '요청한 항목을 찾을 수 없습니다.' };
  throw new Error(data?.message || messages[response.status] || '처리 중 문제가 발생했습니다.');
}

function board(slug) {
  return '/api/boards/' + encodeURIComponent(slug);
}

function query(parameters) {
  const entries = Object.entries(parameters).filter(([, value]) => value != null && value !== '');
  return entries.length ? '?' + new URLSearchParams(entries) : '';
}

export const api = {
  session: () => request(authPath + '/session'),
  login: (credentials, session) => request(authPath + '/login', {
    method: 'POST', body: new URLSearchParams(credentials), session,
  }),
  logout: (session) => request(authPath + '/logout', { method: 'POST', session }),
  register: (body, session) => request(authPath + '/register', { method: 'POST', body, session }),
  boards: () => request('/api/boards'),
  board: (slug, signal) => request(board(slug), { signal }),
  settings: () => request('/api/admin/boards'),
  saveBoard: (body, slug, session) => request('/api/admin/boards' + (slug ? '/' + encodeURIComponent(slug) : ''),
    { method: slug ? 'PUT' : 'POST', body, session }),
  posts: (slug, parameters, signal) => request(board(slug) + '/posts' + query(parameters), { signal }),
  post: (slug, id) => request(board(slug) + '/posts/' + id),
  replies: (slug, id, after) => request(board(slug) + '/posts/' + id + '/replies' + query({ after })),
  savePost: (slug, id, body, session) => request(board(slug) + '/posts' + (id ? '/' + id : ''),
    { method: id ? 'PUT' : 'POST', body, session }),
  deletePost: (slug, id, session) => request(board(slug) + '/posts/' + id, { method: 'DELETE', session }),
  pin: (slug, id, pinned, session) => request(board(slug) + '/posts/' + id + '/pin' + query({ pinned }),
    { method: 'PUT', session }),
  accept: (slug, id, answerId, session) => request(board(slug) + '/posts/' + id + '/accept/' + answerId,
    { method: 'PUT', session }),
};
