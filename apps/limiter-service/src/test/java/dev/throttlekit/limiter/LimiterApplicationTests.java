package dev.throttlekit.limiter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(properties = "management.server.port=0")
@Import(TestcontainersConfiguration.class)
class LimiterApplicationTests {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void contextLoadsAndFlywayCreatesSchema() {
        Integer tables = jdbc.sql("""
                SELECT count(*) FROM information_schema.tables
                WHERE table_name IN ('rate_rule','rule_override','api_credential','rule_audit')
                """).query(Integer.class).single();
        assertThat(tables).isEqualTo(4);
    }

    @Test
    void redisIsReachable() {
        redis.opsForValue().set("smoke", "ok");
        assertThat(redis.opsForValue().get("smoke")).isEqualTo("ok");
    }
}
