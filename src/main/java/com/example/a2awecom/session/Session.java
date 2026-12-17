package com.example.a2awecom.session;

/**
 * One chat user's link to the agent.
 *
 * @param key       session key, e.g. "wecom:zhangsan" (see Bridge.sessionKey)
 * @param contextId A2A contextId sent on every turn for this user
 * @param taskId    last taskId returned by the agent
 * @param taskState last task state (input-required, completed, ...)
 */
public record Session(String key, String contextId, String taskId, String taskState, String userId,
                      int turns, long createdAt, long updatedAt) {

    public static Session create(String key, String userId, String contextId) {
        long now = System.currentTimeMillis();
        return new Session(key, contextId, null, null, userId, 0, now, now);
    }

    public Session withResult(String contextId, String taskId, String taskState, boolean countTurn) {
        return new Session(key, contextId, taskId, taskState, userId, countTurn ? turns + 1 : turns, createdAt,
                System.currentTimeMillis());
    }

    public boolean expired(double ttlHours) {
        return ttlHours > 0 && System.currentTimeMillis() - updatedAt > (long) (ttlHours * 3_600_000);
    }
}
