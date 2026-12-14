/**
 * 보안 화면을 직접 열면 로그인 후 해당 화면으로 복귀합니다. JSON API는 미인증 시401을 반환합니다.
 * 로그인 복귀 주소는 고객 전용 세션 키에 저장하여 관리자 화면의 복귀 주소와 섞이지 않게 합니다.
 * 신규 코인 출금은 withdrawalsecurity 모듈의 허용 주소 검사를 거칩니다.
 *
 * <p>고객 로그인 시작은 /trade/login, 운영자 시작은 /admin/login입니다. 비밀번호 입력은 인증 서버에서 처리합니다.
 * <p>고객 거래·입출금 화면.
 *
 * <p>customer/layout.html에서 거래·자산·입출금·보안 메뉴를 공통으로 제공합니다. 화면 내 바로가기는 기존 영역으로
 * 이동하며 거래 API, 요청 번호, 금액 계산을 변경하지 않습니다.
 *
 * <p>고객이 브라우저에서 로그인하고 매수 버튼을 누릅니다. 화면 전용으로 돈 계산을 다시 만들지 않고 기존 고객 API의 검증과 접수 흐름을 사용합니다.
 *
 * <p>읽는 순서: CustomerWebConfiguration → CustomerWebIdentity → CustomerTradeController →
 * CustomerTransferController.
 *
 * <p>고객 신원 처리를 CustomerWebIdentity에 모읍니다. 주문과 입출금의 화면 흐름은 분리하고 금융 계산은 API/엔진을 재사용합니다. 프론트는 현재
 * Thymeleaf 기반입니다.
 *
 * <p>장애 시: 인증 서버의 일시 장애를 무조건 로그아웃과 같은 상황으로 처리하지 않습니다. 같은 고객의 병렬 토큰 갱신을 조정합니다. 주문 응답 유실 시 새 요청 번호로
 * 다시 주문하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/customer.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.customer;
