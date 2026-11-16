/**
 * 분석 입력과 확정 업무 outbox 발송, 관리자 조회를 연결합니다. 공통 JAR → TitanEvents → AnalyticsRelay/Controller 순서로 읽습니다.
 * 잔고/출금 판단에는 분석 결과를 사용하지 않습니다. 문서: titan-exchange-docs/learning/modules/analytics.md
 */
package com.titanexchange.analytics;
