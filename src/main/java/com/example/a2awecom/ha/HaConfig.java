package com.example.a2awecom.ha;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.example.a2awecom.config.ProxyProperties;

/**
 * Picks the leader elector and idempotency store from proxy.ha.mode:
 * memory (default, no Redis) or redis (activate profile "redis", which also re-enables
 * Spring's Redis auto-configuration; see application-redis.yml).
 */
@Configuration
public class HaConfig {

    private static String instanceId() {
        return ManagementFactory.getRuntimeMXBean().getName() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static boolean redis(ProxyProperties props) {
        return "redis".equalsIgnoreCase(props.getHa().getMode());
    }

    @Bean
    public LeaderElector leaderElector(ProxyProperties props, ObjectProvider<StringRedisTemplate> redis) {
        ProxyProperties.Ha ha = props.getHa();
        if (redis(props)) {
            return new RedisLeaderElector(required(redis), ha.getLeaderKey(), Duration.ofSeconds(ha.getLeaderTtlSeconds()),
                    instanceId());
        }
        return new AlwaysLeaderElector(instanceId());
    }

    @Bean
    public IdempotencyStore idempotencyStore(ProxyProperties props, ObjectProvider<StringRedisTemplate> redis) {
        ProxyProperties.Ha ha = props.getHa();
        Duration ttl = Duration.ofMinutes(ha.getIdempotencyTtlMinutes());
        if (redis(props)) {
            return new RedisIdempotencyStore(required(redis), ha.getIdempotencyKeyPrefix(), ttl);
        }
        return new InMemoryIdempotencyStore(ttl, 20_000);
    }

    private static StringRedisTemplate required(ObjectProvider<StringRedisTemplate> redis) {
        StringRedisTemplate t = redis.getIfAvailable();
        if (t == null) {
            throw new IllegalStateException("proxy.ha.mode=redis but no Redis connection is configured; "
                    + "run with --spring.profiles.active=redis and set spring.data.redis.*");
        }
        return t;
    }
}
