package com.titan.analytics.streams;

import com.titan.analytics.core.AnalyticsEvent;
import com.titan.analytics.kafka.JsonSerde;
import java.time.*;
import org.apache.kafka.streams.processor.api.*;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.WindowStore;

/** 입력 검증과 25시간 중복 기억. 원본 개인정보/본문은 오류 토픽에 복사하지 않습니다. */
final class EventGate extends ContextualProcessor<String, String, String, Object> {
  static final String STORE = "seen-events";
  private final JsonSerde<AnalyticsEvent> json = new JsonSerde<>(AnalyticsEvent.class);
  private WindowStore<String, String> seen;

  public void init(ProcessorContext<String, Object> context) {
    super.init(context);
    seen = context.getStateStore(STORE);
  }

  public void process(Record<String, String> record) {
    AnalyticsEvent event;
    try {
      event = json.read(record.value());
    } catch (RuntimeException error) {
      reject(record, "INVALID_EVENT");
      return;
    }
    if (event == null || !event.subject().equals(record.key())) {
      reject(record, "INVALID_KEY");
      return;
    }
    long timestamp = event.occurredAt().toEpochMilli();
    if (timestamp > context().currentSystemTimeMs() + 60000
        || timestamp < context().currentStreamTimeMs() - Duration.ofHours(24).toMillis()) {
      reject(record, "LATE_OR_FUTURE_EVENT");
      return;
    }
    String id = event.eventId().toString();
    // 같은 ID의 내용은 불변입니다. 추적용 부모/수집 시각은 발송 시도마다 달라질 수 있습니다.
    String fingerprint =
        event.occurredAt()
            + "|"
            + event.subject()
            + "|"
            + event.category()
            + "|"
            + event.dimension()
            + "|"
            + event.amount().stripTrailingZeros().toPlainString()
            + "|"
            + event.unit();
    try (var entries = seen.fetch(id, Instant.EPOCH, Instant.ofEpochMilli(Long.MAX_VALUE))) {
      if (entries.hasNext()) {
        if (!entries.next().value.equals(fingerprint)) reject(record, "EVENT_ID_CONFLICT");
        return;
      }
    }
    try (var trace =
        new com.titan.analytics.kafka.EventTrace(event.rootUuid(), event.parentUuid())) {
      trace.step("STREAM_ACCEPTED");
      seen.put(id, fingerprint, timestamp);
      var accepted =
          new AnalyticsEvent(
              event.schemaVersion(),
              event.eventId(),
              event.occurredAt(),
              event.receivedAt(),
              event.subject(),
              event.category(),
              event.dimension(),
              event.amount(),
              event.unit(),
              event.rootUuid(),
              trace.execution());
      context().forward(new Record<>(record.key(), accepted, timestamp), "accepted-events");
      trace.step("STREAM_FORWARDED");
    }
  }

  private void reject(Record<String, String> record, String reason) {
    var metadata = context().recordMetadata();
    String position =
        metadata.map(m -> m.topic() + ":" + m.partition() + ":" + m.offset()).orElse("unknown");
    context().forward(new Record<>(position, reason, record.timestamp()), "rejected-events");
  }
}
