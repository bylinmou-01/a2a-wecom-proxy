package com.example.a2awecom.ha;

/** Default for a single instance (proxy.ha.mode=memory): always leader. */
public class AlwaysLeaderElector implements LeaderElector {

    private final String instanceId;

    public AlwaysLeaderElector(String instanceId) {
        this.instanceId = instanceId;
    }

    @Override
    public boolean tryAcquire() {
        return true;
    }

    @Override
    public boolean renew() {
        return true;
    }

    @Override
    public void release() {
    }

    @Override
    public String instanceId() {
        return instanceId;
    }
}
