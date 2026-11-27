package com.titanexchange.common;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Redis 기술 접근만 담당합니다. 장애를 빈 값으로 숨기지 않습니다. */
public final class RedisStore {
  private final StringRedisTemplate redis;

  public RedisStore(StringRedisTemplate redis) {
    this.redis = redis;
  }

  public String get(String key) {
    return redis.opsForValue().get(key);
  }

  public void put(String key, String value, Duration ttl) {
    if (ttl.isNegative() || ttl.isZero()) throw new IllegalArgumentException("TTL은 양수여야 합니다.");
    redis.opsForValue().set(key, value, ttl);
  }

  public boolean delete(String key) {
    return Boolean.TRUE.equals(redis.delete(key));
  }

  public List<String> getMany(List<String> keys) {
    return redis.opsForValue().multiGet(keys);
  }

  public <T> T getJson(String key, Class<T> type) {
    String value = get(key);
    return value == null ? null : JsonSupport.mapper().readValue(value, type);
  }

  public void putJson(String key, Object value, Duration ttl) {
    put(key, JsonSupport.mapper().writeValueAsString(value), ttl);
  }

  public <T> T execute(RedisScript<T> script, List<String> keys, Object... arguments) {
    return redis.execute(script, keys, arguments);
  }
}
