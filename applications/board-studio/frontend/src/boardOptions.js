export const boardTypes = {
  BASIC: '기본형', SHORT: '단답형', THREAD: '계층형', NOTICE: '공지형', QA: '질문·답변형',
};

export const pagingModes = {
  NUMBER: '페이지 번호', MORE: '더 보기', SCROLL: '자동 스크롤',
};

export const accessLabels = { PUBLIC: '누구나', MEMBER: '로그인 사용자', OPERATOR: '운영자' };

export const defaultBoardSettings = {
  name: '', slug: '', type: 'BASIC', paging: 'NUMBER', pageSize: 20,
  showNumbers: false, active: true, readAccess: 'PUBLIC', writeAccess: 'MEMBER',
  replyAccess: 'MEMBER', shortLimit: 100, maxDepth: 3, moderator: '',
};
