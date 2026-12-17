package com.example.a2awecom.ha;

import java.time.Duration;

import org.springframework.data.redis.core.StringRedisTemplate;

/** SETNX-style dedup shared by all instances. Profile "redis". NOT tested against a real Redis yet. */
public class RedisIdempotencyStore implements IdempotencyStore {

    private final StringRedisTemplate redis;
    private final String prefix;
    private final Duration ttl;

    public RedisIdempotencyStore(StringRedisTemplate redis, String prefix, Duration ttl) {
        this.redis = redis;
        this.prefix = prefix;
        this.ttl = ttl;
    }

    @Override
    public boolean firstSeen(String key) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(prefix + key, "1", ttl));
    }
}
