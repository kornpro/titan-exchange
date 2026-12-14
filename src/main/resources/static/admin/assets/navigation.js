// 메뉴 표시는 편의 기능입니다. 실제 접근 권한은 서버에서 검사합니다.
const menu = document.querySelector('.admin-menu');
if (menu) {
  const links = Array.from(menu.querySelectorAll('a'));
  const current = links
    .filter((link) => {
      const path = new URL(link.href).pathname;
      return location.pathname === path ||
        (path !== '/admin' && location.pathname.startsWith(path + '/'));
    })
    .sort((left, right) => right.pathname.length - left.pathname.length)[0];

  if (current) current.setAttribute('aria-current', 'page');
  menu.querySelectorAll('details').forEach((group) => {
    group.open = current ? group.contains(current) : false;
  });
}

// 넓은 조회 표만 가로로 움직입니다. 페이지 전체가 옆으로 밀리지 않게 합니다.
document.querySelectorAll('main table').forEach((table) => {
  if (table.closest('.table-responsive')) return;
  const region = document.createElement('div');
  region.className = 'table-responsive';
  region.tabIndex = 0;
  region.setAttribute('role', 'region');
  region.setAttribute('aria-label', '조회 결과 표 · 가로 스크롤 가능');
  table.before(region);
  region.append(table);
});
