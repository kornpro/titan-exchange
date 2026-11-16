package com.titan.analytics.kafka;

import org.apache.kafka.common.serialization.*;
import tools.jackson.databind.json.JsonMapper;

/** 공통 JSON 형식. 금융 서명용 정규화 JSON에는 사용하지 않습니다. */
public final class JsonSerde<T> implements Serde<T> {
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final Class<T> type;

  public JsonSerde(Class<T> type) {
    this.type = type;
  }

  public Serializer<T> serializer() {
    return (topic, value) -> value == null ? null : mapper.writeValueAsBytes(value);
  }

  public Deserializer<T> deserializer() {
    return (topic, value) -> value == null ? null : mapper.readValue(value, type);
  }

  public String write(T value) {
    return mapper.writeValueAsString(value);
  }

  public T read(String value) {
    return mapper.readValue(value, type);
  }
}
