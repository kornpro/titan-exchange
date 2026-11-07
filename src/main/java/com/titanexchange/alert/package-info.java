/**
 * 운영 장애·복구 경보.
 *
 * <p>인증 공개키 서버나 Kafka가 고장 나면 운영자가 알아야 합니다. 주문 요청 스레드가 직접 경보 서버의 응답을 기다리면 장애가 번지므로 감지와 전송을 분리합니다.
 *
 * <p>읽는 순서: JwksFailureMonitor → JwksAlertSchedule → OperationalAlertMapper →
 * OperationalAlertSchedule.
 *
 * <p>경보 전달 형식/전송은 공통입니다. Kafka 상태 변화, JWKS 실패, 지갑 점검 결과를 무엇으로 판단할지는 각 감지 모듈에 있습니다. 고객 주문 결과 알림과는
 * 목적이 다릅니다.
 *
 * <p>장애 시: 경보 수신처도 고장 날 수 있어 보관/재시도가 필요합니다. 알림 실패 때문에 이미 확정된 거래를 되돌리지 않습니다. 인증 요청 스레드에서 경보 DB 저장과
 * 외부 HTTP를 직접 하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/alert.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.alert;
