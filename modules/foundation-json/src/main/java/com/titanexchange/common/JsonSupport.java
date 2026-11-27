package com.titanexchange.common;

import tools.jackson.databind.json.JsonMapper;

/** 기본 JSON 형식만 공유합니다. 별도 서명/보관 형식의 Mapper는 호출자가 소유합니다. */
public final class JsonSupport {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private JsonSupport() {}

  public static JsonMapper mapper() {
    return MAPPER;
  }
}
