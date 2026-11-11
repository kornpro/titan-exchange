/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>일반 HTTP 결과 알림.
 *
 * <p>주문은 성공했는데 외부 수신기가 응답하지 않습니다. 주문을 되돌리는 대신 “보낼 알림”을 DB에 남기고 다시 보냅니다.
 *
 * <p>읽는 순서: OutboxConfiguration → OutboxWorker → OutboxStore → OutboxSender.
 *
 * <p>외부 통신과 DB 상태 관리를 나눕니다. Kafka 결과 전달, 회사별 서명 콜백, 운영 경보와 목적/계약이 다릅니다. 이름이 비슷해도 모든 채널이 이
 * OutboxSender를 공유하는 것은 아닙니다.
 *
 * <p>장애 시: 수신 성공 뒤 내부 완료 저장 전에 중단되면 다시 발송할 수 있습니다. 수신기도 같은 이벤트의 중복을 처리해야 합니다. 만료 복구는 실패로 단정하지 않고
 * UNKNOWN으로 기록합니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/outbox.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.outbox;
