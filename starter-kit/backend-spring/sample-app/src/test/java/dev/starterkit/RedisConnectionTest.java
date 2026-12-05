package dev.starterkit;

import java.time.Duration;
import java.util.UUID;

import dev.starterkit.integration.RedisCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig({RedisConnectionTest.Connection.class, RedisCache.class})
@TestPropertySource(properties = "starter.integrations.redis.enabled=true")
@EnabledIfEnvironmentVariable(named = "STARTER_TEST_REDIS_PORT", matches = "[0-9]+")
class RedisConnectionTest {
    @Autowired RedisCache cache;
    @Autowired StringRedisTemplate redis;

    @Configuration(proxyBeanMethods = false)
    static class Connection {
        @Bean
        LettuceConnectionFactory redisConnection(@Value("${STARTER_TEST_REDIS_PORT}") int port) {
            return new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        }

        @Bean
        StringRedisTemplate redisTemplate(LettuceConnectionFactory connection) {
            return new StringRedisTemplate(connection);
        }
    }

    @Test
    void storesReadsAndEvictsWithAnExplicitTtl() {
        String key = "starter-test:" + UUID.randomUUID();
        try {
            cache.put(key, "actual Redis", Duration.ofSeconds(30));
            assertEquals("actual Redis", cache.get(key).orElseThrow());
            long ttl = redis.getExpire(key);
            assertTrue(ttl > 0 && ttl <= 30);
            assertTrue(cache.evict(key));
            assertTrue(cache.get(key).isEmpty());
        } finally {
            cache.evict(key);
        }
    }
}
