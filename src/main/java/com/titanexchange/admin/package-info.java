/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>신규 금융 접수의 모의 심사는 compliance 패키지와 연결합니다. 기존 접수 건을 자동 동결하지 않습니다.
 *
 * <p>관리자 화면·권한·감사.
 *
 * <p>admin/layout.html은 업무별 메뉴, admin/home.html은 업무 바로가기와 점검 상태를 제공합니다. 메뉴의 권한·기능
 * 조건은 서버에서 평가하며 navigation.js는 현재 메뉴 표시와 표 스크롤만 담당합니다.
 *
 * <p>로그인 시작은 /admin/login이며 고객 시작 /trade/login과 구분합니다. 기존 고객 인증만으로 관리자 로그인을
 * 건너뛰지 않고 재인증하며, 화면 테마와 무관하게 관리자 등록·메뉴 권한을 검사합니다.
 *
 * <p>관리자가 주문을 취소하거나 시장을 멈추려면 로그인만으로 충분하지 않습니다. 해당 조치 권한과 사유가 있어야 하고 누가 무엇을 했는지 기록해야 합니다.
 *
 * <p>AdminNavigationAdvice는 기능 설정을 화면에 전달합니다. 메뉴는 기능 활성화와 사용자 권한을 함께 확인하며, 서버 권한 검사는 그대로 유지합니다.
 *
 * <p>읽는 순서: AdminSecurityConfiguration → AdminAuthorization → AdminAccess → AdminController.
 *
 * <p>권한·감사 검색·화면 layout은 공통입니다. 실제 거래 변경은 trading, 점검은 reconciliation, 정산 화면은 settlement, 회사 관리는
 * partner에 둡니다. admin 폴더만 읽으면 모든 관리자 업무가 끝나는 것은 아닙니다.
 *
 * <p>장애 시: 권한이 없으면 조치를 실행하지 않습니다. 금융 변경은 엔진 안에서 다시 권한/상태를 검사하는 경로를 사용합니다. 감사·사유를 생략하거나 GET 조회에 변경
 * 부작용을 넣지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/admin.md">모듈
 * 설명서</a>를 참고하세요.
 *
 * <p>증설 점검은 AdminCapacityController에서 시작합니다. CapacityPlanner는 가정만 계산하고, CapacityInventory와
 * CapacityMapper는 통계·파티션을 제한 조회합니다. 금융 상태와 실행 설정은 변경하지 않습니다.
 */
package com.titanexchange.admin;
