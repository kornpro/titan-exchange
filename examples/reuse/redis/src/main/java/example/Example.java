package example;

import com.titanexchange.common.RedisStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Duration;

public class Example {
  // 호출하는 앱이 연결 객체의 생성/종료를 소유합니다. 라이브러리는 몰래 서버를 띄우지 않습니다.
  public static void save(StringRedisTemplate connection) {
    new RedisStore(connection).put("example:key", "value", Duration.ofMinutes(1));
  }
  public static void main(String[] args) {
    var store = new RedisStore(new StringRedisTemplate());
    try {
      store.put("example:key", "value", Duration.ZERO);
      throw new AssertionError("invalid TTL accepted");
    } catch (IllegalArgumentException expected) { }
    System.out.println("PASS: independent Redis API + validation; real Redis: dev/redis/verify.py");
  }
}
