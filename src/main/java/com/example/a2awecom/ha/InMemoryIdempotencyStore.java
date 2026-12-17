package com.example.a2awecom.ha;

import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** In-process TTL set. Enough for one instance. */
public class InMemoryIdempotencyStore implements IdempotencyStore {

    private final Map<String, Long> seen = new ConcurrentHashMap<>();
    private final long ttlMillis;
    private final int maxEntries;

    public InMemoryIdempotencyStore(Duration ttl, int maxEntries) {
        this.ttlMillis = ttl.toMillis();
        this.maxEntries = maxEntries;
    }

    @Override
    public boolean firstSeen(String key) {
        long now = System.currentTimeMillis();
        if (seen.size() > maxEntries) {
            evict(now);
        }
        Long prev = seen.putIfAbsent(key, now);
        if (prev == null) {
            return true;
        }
        if (now - prev > ttlMillis) {
            return seen.replace(key, prev, now);
        }
        return false;
    }

    private void evict(long now) {
        for (Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator(); it.hasNext(); ) {
            if (now - it.next().getValue() > ttlMillis) {
                it.remove();
            }
        }
    }
}
