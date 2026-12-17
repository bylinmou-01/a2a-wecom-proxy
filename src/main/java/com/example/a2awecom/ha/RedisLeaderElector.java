package com.example.a2awecom.ha;

import java.time.Duration;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Redis lease lock (SET key instanceId NX PX ttl), renewed and released only by its owner.
 * Enabled with profile "redis" (proxy.ha.mode=redis). NOT tested against a real Redis yet.
 */
public class RedisLeaderElector implements LeaderElector {

    private static final DefaultRedisScript<Long> RENEW = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final String key;
    private final Duration ttl;
    private final String instanceId;

    public RedisLeaderElector(StringRedisTemplate redis, String key, Duration ttl, String instanceId) {
        this.redis = redis;
        this.key = key;
        this.ttl = ttl;
        this.instanceId = instanceId;
    }

    @Override
    public boolean tryAcquire() {
        Boolean ok = redis.opsForValue().setIfAbsent(key, instanceId, ttl);
        return Boolean.TRUE.equals(ok);
    }

    @Override
    public boolean renew() {
        Long r = redis.execute(RENEW, List.of(key), instanceId, String.valueOf(ttl.toMillis()));
        return r != null && r == 1L;
    }

    @Override
    public void release() {
        redis.execute(RELEASE, List.of(key), instanceId);
    }

    @Override
    public String instanceId() {
        return instanceId;
    }
}
