package dev.starterkit.integration;

import java.time.Duration;
import java.util.Optional;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** String cache with explicit TTL. Choose a service-specific prefix for each key. */
@Component
@ConditionalOnProperty(prefix = "starter.integrations.redis", name = "enabled", havingValue = "true")
public class RedisCache {
    private final StringRedisTemplate redis;

    public RedisCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void put(String key, String value, Duration ttl) {
        if (ttl.toMillis() < 1) {
            throw new IllegalArgumentException("Cache TTL must be at least one millisecond");
        }
        redis.opsForValue().set(key, value, ttl);
    }

    public Optional<String> get(String key) {
        return Optional.ofNullable(redis.opsForValue().get(key));
    }

    public boolean evict(String key) {
        return Boolean.TRUE.equals(redis.delete(key));
    }
}
