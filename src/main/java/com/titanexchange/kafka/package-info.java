/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>Kafka 주문 결과 전달.
 *
 * <p>주문을 DB에 확정했는데 알림 서버가 잠시 꺼져 있습니다. 거래 결과를 발송 대기 기록에 남겨 두고 Kafka로 나중에 전달하면 후속 작업을 이어갈 수 있습니다.
 *
 * <p>읽는 순서: KafkaOrderClients → KafkaOrderPublisher → KafkaOrderReceiver → KafkaOrderWorker.
 *
 * <p>현재 범용 KafkaUtils는 없습니다. KafkaOrderClients는 공통 설정 역할이지만 주문 스트림 전용입니다. 파티션 0과 키 orders를 사용합니다.
 * JSON·추적도 현재 발행/수신 클래스에 있습니다. 다른 업무로 확장할 때 연결·직렬화·추적은 공유할 수 있지만 순서·중복·실패 정책은 업무별로 남겨야 합니다.
 *
 * <p>장애 시: Kafka 성공 뒤 DB 완료 기록 전에 끊기면 같은 이벤트가 재전달될 수 있어 Inbox가 필요합니다. DB 중복 수신이어도 Redis 갱신은 재시도합니다.
 * Kafka 장애 시 대기를 보관하되 적체 한도를 넘으면 신규 주문을 제한합니다. Kafka만으로 DB까지 정확히 한 번 처리가 자동 보장되는 것은 아닙니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/kafka.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.kafka;
