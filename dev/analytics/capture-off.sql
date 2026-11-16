-- 새 업무 수집만 중지합니다. 이미 쌓인 outbox는 relay가 계속 발송합니다.
UPDATE exchange.analytics_capture_settings SET enabled=FALSE WHERE id=1;
