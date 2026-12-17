package com.example.a2awecom.ha;

/** msgid de-duplication: WeCom may redeliver a callback, and with hot standby two instances could see it. */
public interface IdempotencyStore {

    /** Atomically mark {@code key} as seen. Returns true the first time, false for a duplicate. */
    boolean firstSeen(String key);
}
