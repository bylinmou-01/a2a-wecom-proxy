package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.example.a2awecom.ha.InMemoryIdempotencyStore;

class InMemoryIdempotencyStoreTest {

    @Test
    void firstSeenOnlyOnceWithinTtl() throws Exception {
        InMemoryIdempotencyStore s = new InMemoryIdempotencyStore(Duration.ofMillis(200), 100);
        assertThat(s.firstSeen("m1")).isTrue();
        assertThat(s.firstSeen("m1")).isFalse();
        assertThat(s.firstSeen("m2")).isTrue();
        Thread.sleep(300);
        assertThat(s.firstSeen("m1")).isTrue();
    }
}
