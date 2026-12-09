import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';

const base = process.env.PORTAL_TEST_URL || 'http://127.0.0.1:18489';
const adminPassword = process.env.PORTAL_ADMIN_PASSWORD;
const memberPassword = process.env.PORTAL_MEMBER_PASSWORD;
assert(adminPassword && memberPassword, '두 포털 테스트 비밀번호가 필요합니다.');

async function login(username, password) {
  const first = await fetch(base + '/portal/auth/session');
  assert.equal(first.status, 200);
  const session = await first.json();
  const login = await fetch(base + '/portal/auth/login', {
    method: 'POST',
    headers: { cookie: first.headers.getSetCookie()[0].split(';')[0], [session.csrfHeader]: session.csrfToken },
    body: new URLSearchParams({ username, password }),
  });
  assert.equal(login.status, 204);
  const cookie = login.headers.getSetCookie()[0].split(';')[0];
  assert(cookie.startsWith('PORTAL_EXAMPLE_SESSION='));
  const current = await fetch(base + '/portal/auth/session', { headers: { cookie } });
  assert.equal(current.status, 200);
  const token = await current.json();
  assert.equal(token.username, username);
  return async (path, status, method = 'GET', data) => {
    const headers = { cookie, [token.csrfHeader]: token.csrfToken };
    if (data) headers['content-type'] = 'application/json';
    const response = await fetch(base + path, {
      method, headers, body: data ? JSON.stringify(data) : undefined,
    });
    assert.equal(response.status, status, method + ' ' + path + ' → ' + (await response.clone().text()).slice(0, 300));
    return response.headers.get('content-type')?.includes('json') ? response.json() : response.text();
  };
}

const admin = await login('portal_admin', adminPassword);
const member = await login('portal_member', memberPassword);
assert.equal((await member('/portal/profile', 200)).displayName, '포털 직원');
assert.equal((await admin('/portal/profile', 200)).role, 'ADMIN');
assert.match(await member('/community/', 200), /\/community\/assets\//);
await member('/api/admin/boards', 403);
await member('/portal/auth/register', 404, 'POST', { username: 'unused' });

const slug = 'host-check-' + randomBytes(4).toString('hex');
const settings = {
  slug, name: '포털 통합 API 검사', type: 'THREAD', paging: 'NUMBER', pageSize: 10,
  showNumbers: false, active: true, readAccess: 'MEMBER', writeAccess: 'MEMBER',
  replyAccess: 'OPERATOR', shortLimit: 100, maxDepth: 2,
};
await admin('/api/admin/boards', 400, 'POST', { ...settings, moderator: 'missing-account' });
const board = await admin('/api/admin/boards', 201, 'POST', { ...settings, moderator: 'portal_admin' });
assert.equal(board.moderator, 'portal_admin');

const posts = '/api/boards/' + slug + '/posts';
const question = await member(posts, 201, 'POST', { title: '기존 포털 계정 문의', body: '게시판 통합 검사' });
assert.equal(question.author, 'portal_member');
await member(posts, 403, 'POST', { parentId: question.id, body: '허용되지 않는 일반 회원 답글' });
const reply = await admin(posts, 201, 'POST', { parentId: question.id, body: '포털 관리자가 쓴 답글' });
assert.equal(reply.author, 'portal_admin');
assert.equal((await member(posts + '/' + question.id + '/replies', 200)).posts[0].id, reply.id);
assert.match(await member('/community/boards/' + slug + '/posts/' + question.id, 200), /\/community\/assets\//);

console.log('포털 세션·기존 사용자 조회·관리자 권한·문의와 답글·상세 직접 접속 검증 통과');
