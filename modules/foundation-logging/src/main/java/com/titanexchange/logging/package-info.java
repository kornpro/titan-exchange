/**
 * UUID·MDC·실행 순서 로그. foundation-logging은 추적과 Logback 필터, foundation-servlet은 웹 요청 필터를
 * 제공하므로 웹 서버 없이도 추적을 사용할 수 있습니다. 최소 예제: examples/reuse/logging 및 servlet.
 *
 * <p>한 주문에서 엔진 처리와 비동기 알림이 이어집니다. 각 실행에 이름표를 붙이고 부모를 남기면 어느 주문에서 시작된 작업인지 찾을 수 있습니다.
 *
 * <p>읽는 순서: Slf4jMDCFilter → Slf4jMDCFilterConfiguration → TraceContext → MdcScope.
 *
 * <p>추적 정보 생성/정리는 공통입니다. “주문 접수”, “외부 지급 불명확” 같은 업무 사건 메시지는 각 업무 클래스가 남깁니다. 유틸에서 업무 의미를 추측하지 않습니다.
 *
 * <p>장애 시: 스레드가 달라지면 MDC가 저절로 전달된다고 가정하지 않습니다. TracedTask 래퍼를 재실행하지 않고 재시도마다 새 실행 UUID를 만듭니다. 병렬 자식
 * 전체를 한 sequence로 정렬하면 업무 전체 순서를 보장할 수 없습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/logging.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.logging;
