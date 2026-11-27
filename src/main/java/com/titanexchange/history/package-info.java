/**
 * 고객의 과거 주문·체결 조회를 금융 원본 DB에서 분리합니다.
 *
 * <p>주문과 잔고는 원본에 함께 저장합니다. TradeHistoryProjection은 확정된 체결만 고객별 이력 DB에 복사하고, 두 고객의 복사가 끝난 뒤 완료 표시를
 * 남깁니다. TradeHistoryReads는 고객 권한과 미전달 기록을 확인한 후 샤드 또는 ReplicaReads를 선택합니다. 늦거나 고장 난 조회 DB 대신 원본을
 * 읽으며 잔고 판단에는 복제본을 사용하지 않습니다.
 *
 * <p>읽는 순서와 장애 예시: titan-exchange-docs/learning/modules/history.md.
 */
package com.titanexchange.history;
