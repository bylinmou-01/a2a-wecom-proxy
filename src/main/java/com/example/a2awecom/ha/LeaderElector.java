package com.example.a2awecom.ha;

/**
 * Single active instance + hot standby: only the leader holds the WeCom long connection
 * (one bot = one connection; a second connection would split or kick the first).
 *
 * <p>WecomWsClient calls {@link #tryAcquire()} before connecting, {@link #renew()} every
 * ttl/3 while connected (closing the connection if it returns false), and {@link #release()}
 * when the connection ends.
 */
public interface LeaderElector {

    /** Try to become leader. Non-blocking. */
    boolean tryAcquire();

    /** Extend the lease. False = leadership lost; stop the connection. */
    boolean renew();

    void release();

    /** Identifier of this instance (for logs). */
    String instanceId();
}
