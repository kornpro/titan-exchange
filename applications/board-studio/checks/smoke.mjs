import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';

const base = process.env.BOARD_TEST_URL || 'http://127.0.0.1:18487';
const adminUser = process.env.BOARD_ADMIN_USER || 'admin';
const adminPassword = process.env.BOARD_ADMIN_PASSWORD;
assert(adminPassword, 'BOARD_ADMIN_PASSWORD가 필요합니다.');

function browser() {
  let cookie = '';
  let session;
  return {
    async call(path, { method = 'GET', data, status = 200, csrf = true } = {}) {
      const headers = new Headers();
      if (cookie) headers.set('Cookie', cookie);
      if (csrf && session) headers.set(session.csrfHeader, session.csrfToken);
      if (data && !(data instanceof URLSearchParams)) {
        headers.set('Content-Type', 'application/json');
        data = JSON.stringify(data);
      }
      const result = await fetch(base + '/api' + path, { method, headers, body: data });
      for (const received of result.headers.getSetCookie()) {
        if (received.startsWith('JSESSIONID=')) cookie = received.split(';')[0];
      }
      const text = await result.text();
      assert.equal(result.status, status, method + ' ' + path + ' → ' + text);
      return result.headers.get('Content-Type')?.includes('json') ? JSON.parse(text) : null;
    },
    async refresh() {
      session = await this.call('/session');
      return session;
    },
    async login(username, password) {
      await this.refresh();
      await this.call('/login', { method: 'POST', data: new URLSearchParams({ username, password }), status: 204 });
      return this.refresh();
    },
  };
}

const guest = browser();
const admin = browser();
const member = browser();
const helper = browser();
const suffix = randomBytes(4).toString('hex');
const helperName = 'helper_' + suffix;
const memberName = 'member_' + suffix;
const password = randomBytes(16).toString('hex');

assert.equal((await guest.refresh()).username, null);
await guest.call('/admin/boards', { status: 401 });
assert.equal((await admin.login(adminUser, adminPassword)).admin, true);
for (const [client, username] of [[member, memberName], [helper, helperName]]) {
  await client.refresh();
  await client.call('/register', { method: 'POST', data: { username, password }, status: 201 });
  assert.equal((await client.login(username, password)).username, username);
}
await member.call('/admin/boards', { status: 403 });

function settings(type, overrides = {}) {
  return { slug: type.toLowerCase() + '-' + suffix, name: '시험 ' + type, type, paging: 'NUMBER',
    pageSize: 2, showNumbers: true, active: true, readAccess: 'PUBLIC', writeAccess: 'MEMBER',
    replyAccess: 'OPERATOR', shortLimit: 5, maxDepth: 2, moderator: helperName, ...overrides };
}

async function makeBoard(type, overrides) {
  const data = settings(type, overrides);
  await admin.call('/admin/boards', { method: 'POST', data, status: 201 });
  return '/boards/' + data.slug;
}

const basic = await makeBoard('BASIC');
assert((await admin.call('/admin/boards')).some((board) => '/boards/' + board.slug === basic));
assert((await guest.call('/boards')).some((board) => '/boards/' + board.slug === basic));
await admin.call('/admin/boards', { method: 'POST', data: settings('BASIC'), status: 409 });
await member.call(basic + '/posts', { method: 'POST', data: { title: '제목', body: '내용' }, csrf: false, status: 403 });
async function create(client, board, data) {
  return client.call(board + '/posts', { method: 'POST', data, status: 201 });
}
for (const title of ['첫째', '둘째', '셋째', '넷째', '다섯째']) {
  await create(member, basic, { title, body: '공통 검색어' });
}
let result = await guest.call(basic + '/posts?page=2&q=검색어');
assert.deepEqual(result.posts.map((post) => post.title), ['셋째', '둘째']);
assert.equal(result.totalPages, 3);
for (const paging of ['MORE', 'SCROLL']) {
  await admin.call('/admin' + basic, { method: 'PUT', data: settings('BASIC', { paging }) });
  const first = await guest.call(basic + '/posts');
  await create(member, basic, { title: '새 글 ' + paging, body: '직전에 올라온 글' });
  const next = await guest.call(basic + '/posts?after=' + first.nextCursor);
  assert.equal(next.posts.length, 2);
  assert(next.posts.every((post) => !first.posts.some((earlier) => earlier.id === post.id)));
}
await admin.call('/admin' + basic, { method: 'PUT', data: settings('SHORT'), status: 409 });

const short = await makeBoard('SHORT');
await member.call(short + '/posts', { method: 'POST', data: { body: '123456' }, status: 400 });
assert.equal((await create(member, short, { body: '12345' })).title, null);

const thread = await makeBoard('THREAD');
const root = await create(member, thread, { title: '문의', body: '문의 내용' });
await member.call(thread + '/posts', { method: 'POST', data: { body: '답변', parentId: root.id }, status: 403 });
const reply = await create(helper, thread, { body: '운영자 답변', parentId: root.id });
const nested = await create(helper, thread, { body: '추가 답변', parentId: reply.id });
await helper.call(thread + '/posts', { method: 'POST', data: { body: '깊이 초과', parentId: nested.id }, status: 400 });
assert.equal((await guest.call(thread + '/posts')).posts.length, 1);
await helper.call(thread + '/posts/' + reply.id, { method: 'PUT', data: { body: '수정한 운영자 답변' } });
assert.equal((await guest.call(thread + '/posts/' + reply.id)).body, '수정한 운영자 답변');
await member.call(thread + '/posts/' + reply.id, { method: 'PUT', data: { body: '다른 사용자의 변경' }, status: 403 });
await member.call(thread + '/posts/' + root.id, { method: 'DELETE', status: 204 });
assert.equal((await guest.call(thread + '/posts/' + root.id)).body, null);
assert.equal((await guest.call(thread + '/posts/' + root.id + '/replies')).posts[0].id, reply.id);

const notice = await makeBoard('NOTICE');
await member.call(notice + '/posts', { method: 'POST', data: { title: '공지', body: '본문' }, status: 403 });
const announcement = await create(helper, notice, { title: '공지', body: '본문' });
await helper.call(notice + '/posts/' + announcement.id + '/pin?pinned=true', { method: 'PUT', status: 204 });
result = await guest.call(notice + '/posts');
assert.equal(result.pinned[0].id, announcement.id);
assert.equal(result.posts.length, 0);

const qa = await makeBoard('QA', { replyAccess: 'MEMBER', readAccess: 'MEMBER' });
await guest.call(qa, { status: 403 });
const question = await create(member, qa, { title: '질문', body: '질문 내용' });
const answer = await create(helper, qa, { body: '답변', parentId: question.id });
await member.call(qa + '/posts/' + question.id + '/accept/' + reply.id, { method: 'PUT', status: 404 });
await member.call(qa + '/posts/' + question.id + '/accept/' + answer.id, { method: 'PUT', status: 204 });
assert.equal((await member.call(qa + '/posts/' + question.id)).acceptedAnswerId, answer.id);
await helper.call(qa + '/posts/' + answer.id, { method: 'DELETE', status: 204 });
assert.equal((await member.call(qa + '/posts/' + question.id)).acceptedAnswerId, null);
await admin.call('/admin' + qa, { method: 'PUT', data: settings('QA', { active: false }) });
await helper.call(qa, { status: 404 });

console.log('게시판 5종, 페이징 3종, 세션·권한, 고정 공지·답변 채택 검증 통과');
